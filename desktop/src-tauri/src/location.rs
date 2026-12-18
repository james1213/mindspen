//! Folder z danymi (profil WebView2, a w nim baza IndexedDB): gdzie leży, czy nowe miejsce się nadaje i przenoszenie.
//!
//! Ustawienie jest w rejestrze, `HKCU\Software\<identyfikator aplikacji>`:
//! - `DataDir` — folder używany teraz (brak = domyślny, `%LOCALAPPDATA%\<identyfikator>`),
//! - `PendingDataDir` — folder wybrany w instalatorze albo w aplikacji, do którego dane trzeba dopiero przenieść.
//!
//! Dane przenosi zawsze aplikacja, gdy WebView2 jest zamknięty. Kolejność jest taka, żeby przerwanie w dowolnej chwili
//! (brak prądu, odłączony dysk) niczego nie straciło: kopia → sprawdzenie → zmiana ustawienia → usunięcie starych plików.

use std::fs;
use std::io;
use std::os::windows::ffi::OsStrExt;
use std::os::windows::fs::OpenOptionsExt;
use std::path::{Component, Path, PathBuf, Prefix};
use std::time::{Duration, Instant};

use windows_sys::Win32::Storage::FileSystem::{GetDriveTypeW, GetVolumeInformationW};
use winreg::enums::HKEY_CURRENT_USER;
use winreg::RegKey;

/// Podfolder, w którym WebView2 trzyma wszystko (nazwę nadaje sam).
pub const PROFILE: &str = "EBWebView";
/// Nasz folder we wskazanym miejscu — żeby nie rozsypać plików np. po całych Dokumentach (ta sama nazwa w nsis/hooks.nsh).
pub const FOLDER: &str = "MindsPen-dane";
/// Kopia w trakcie tworzenia; po przerwaniu zostaje i jest usuwana przy następnej próbie.
const PARTIAL: &str = "EBWebView.przenoszenie";
const DRIVE_REMOTE: u32 = 4;

pub struct Locations {
    key: String,
    pub default: PathBuf,
}

impl Locations {
    pub fn new(identifier: &str, default: PathBuf) -> Self {
        Self { key: format!("Software\\{identifier}"), default }
    }

    fn read(&self, name: &str) -> Option<PathBuf> {
        let value: String = RegKey::predef(HKEY_CURRENT_USER).open_subkey(&self.key).ok()?.get_value(name).ok()?;
        let value = value.trim();
        (!value.is_empty()).then(|| PathBuf::from(value))
    }

    fn write(&self, name: &str, value: Option<&Path>) -> io::Result<()> {
        let (key, _) = RegKey::predef(HKEY_CURRENT_USER).create_subkey(&self.key)?;
        match value {
            Some(path) => key.set_value(name, &path.as_os_str()),
            None => match key.delete_value(name) {
                Err(e) if e.kind() != io::ErrorKind::NotFound => Err(e),
                _ => Ok(()),
            },
        }
    }

    pub fn current(&self) -> PathBuf {
        self.read("DataDir").unwrap_or_else(|| self.default.clone())
    }

    pub fn set_current(&self, dir: &Path) -> io::Result<()> {
        self.write("DataDir", (!same(dir, &self.default)).then_some(dir))
    }

    pub fn pending(&self) -> Option<PathBuf> {
        self.read("PendingDataDir")
    }

    pub fn set_pending(&self, dir: Option<&Path>) -> io::Result<()> {
        self.write("PendingDataDir", dir)
    }

    /// Folder na dane we wskazanym miejscu: `D:\Notatki` → `D:\Notatki\MindsPen-dane`.
    pub fn target_for(&self, choice: &Path) -> PathBuf {
        let named = choice.file_name().is_some_and(|n| n.eq_ignore_ascii_case(FOLDER));
        if named || same(choice, &self.default) { choice.to_path_buf() } else { choice.join(FOLDER) }
    }

    /// Czy dane mogą leżeć w `target` (już po `target_for`). Błąd — zdanie dla użytkownika.
    pub fn check(&self, target: &Path) -> Result<(), String> {
        let current = self.current();
        if same(target, &current) {
            return Err("Dane już są w tym folderze.".into());
        }
        check_place(target)?;
        if normalized(target).starts_with(&format!("{}\\", normalized(&current.join(PROFILE)))) {
            return Err("Nie można przenieść danych do ich własnego podfolderu.".into());
        }
        if target.join(PROFILE).exists() && current.join(PROFILE).exists() {
            return Err("W tym folderze są już dane Mind's Pen. Wybierz inny albo najpierw usuń tamte.".into());
        }
        check_writable(target)
    }
}

// ------------------------------------------------------------------ ścieżki

fn normalized(path: &Path) -> String {
    path.to_string_lossy().replace('/', "\\").trim_end_matches('\\').to_lowercase()
}

pub fn same(a: &Path, b: &Path) -> bool {
    normalized(a) == normalized(b)
}

fn inside(path: &Path, parent: &Path) -> bool {
    same(path, parent) || normalized(path).starts_with(&format!("{}\\", normalized(parent)))
}

fn wide(text: &str) -> Vec<u16> {
    std::ffi::OsStr::new(text).encode_wide().chain(Some(0)).collect()
}

/// Baza wymaga zwykłego dysku: na sieciowym i w folderach chmury, która sama podmienia pliki, mogłaby się uszkodzić.
fn check_place(target: &Path) -> Result<(), String> {
    let root = match target.components().next() {
        Some(Component::Prefix(p)) => match p.kind() {
            Prefix::Disk(d) | Prefix::VerbatimDisk(d) if target.is_absolute() => format!("{}:\\", d as char),
            _ => return Err("Baza nie może leżeć na dysku sieciowym. Wybierz folder na dysku tego komputera.".into()),
        },
        _ => return Err("Podaj pełną ścieżkę folderu, np. D:\\Notatki.".into()),
    };
    let root_wide = wide(&root);
    // SAFETY: wskaźniki na bufory żyjące do końca wywołania, zakończone zerem / o podanej długości
    let (kind, label) = unsafe {
        let mut name = [0u16; 261];
        let ok = GetVolumeInformationW(
            root_wide.as_ptr(), name.as_mut_ptr(), name.len() as u32,
            std::ptr::null_mut(), std::ptr::null_mut(), std::ptr::null_mut(), std::ptr::null_mut(), 0,
        );
        let len = name.iter().position(|&c| c == 0).unwrap_or(0);
        (GetDriveTypeW(root_wide.as_ptr()), if ok != 0 { String::from_utf16_lossy(&name[..len]) } else { String::new() })
    };
    if kind == DRIVE_REMOTE {
        return Err("Baza nie może leżeć na dysku sieciowym. Wybierz folder na dysku tego komputera.".into());
    }
    let cloud = ["OneDrive", "OneDriveConsumer", "OneDriveCommercial"].iter()
        .filter_map(std::env::var_os).filter(|v| !v.is_empty()).any(|dir| inside(target, Path::new(&dir)));
    if cloud || label.to_lowercase().contains("google drive") {
        return Err("Ten folder synchronizuje chmura (OneDrive lub Dysk Google), co mogłoby uszkodzić bazę. \
                    Wybierz zwykły folder — notatki i tak synchronizują się przez serwer.".into());
    }
    Ok(())
}

fn check_writable(target: &Path) -> Result<(), String> {
    let existed = target.exists();
    let probe = target.join(".mindspen-test");
    let result = fs::create_dir_all(target).and_then(|()| fs::write(&probe, b"test"));
    let _ = fs::remove_file(&probe);
    if !existed {
        let _ = fs::remove_dir(target); // tylko pusty; utworzy go dopiero przenoszenie
    }
    result.map_err(|e| format!("Nie da się zapisywać w tym folderze: {e}"))
}

// ------------------------------------------------------------------ przenoszenie

struct FileToCopy {
    relative: PathBuf,
    size: u64,
}

fn list(dir: &Path) -> io::Result<(Vec<FileToCopy>, Vec<PathBuf>)> {
    let (mut files, mut dirs, mut todo) = (Vec::new(), Vec::new(), vec![PathBuf::new()]);
    while let Some(relative) = todo.pop() {
        for entry in fs::read_dir(dir.join(&relative))? {
            let entry = entry?;
            let path = relative.join(entry.file_name());
            if entry.file_type()?.is_dir() {
                dirs.push(path.clone());
                todo.push(path);
            } else {
                files.push(FileToCopy { relative: path, size: entry.metadata()?.len() });
            }
        }
    }
    Ok((files, dirs))
}

pub fn size_of(dir: &Path) -> u64 {
    list(&dir.join(PROFILE)).map(|(files, _)| files.iter().map(|f| f.size).sum()).unwrap_or(0)
}

/// Czeka, aż zamknięty WebView2 puści pliki: każdy musi dać się otworzyć na wyłączność.
fn wait_released(dir: &Path, limit: Duration) -> Result<(), String> {
    let start = Instant::now();
    loop {
        let busy = match list(dir) {
            Ok((files, _)) => files.iter().any(|f| {
                let opened = fs::OpenOptions::new().read(true).share_mode(0).open(dir.join(&f.relative));
                matches!(opened, Err(e) if e.kind() != io::ErrorKind::NotFound)
            }),
            Err(_) => true, // pliki właśnie znikają (sprzątanie po zamknięciu)
        };
        if !busy {
            return Ok(());
        }
        if start.elapsed() > limit {
            return Err("Pliki są wciąż używane przez inny program. Zamknij go (np. program antywirusowy lub do kopii) i spróbuj ponownie.".into());
        }
        std::thread::sleep(Duration::from_millis(150));
    }
}

fn copy_checked(src: &Path, dst: &Path, progress: &mut dyn FnMut(u64, u64)) -> io::Result<()> {
    let (files, dirs) = list(src)?;
    let total: u64 = files.iter().map(|f| f.size).sum();
    fs::create_dir_all(dst)?;
    for dir in &dirs {
        fs::create_dir_all(dst.join(dir))?;
    }
    let mut done = 0;
    progress(0, total);
    for file in &files {
        let to = dst.join(&file.relative);
        fs::copy(src.join(&file.relative), &to)?;
        // Na dysku, a nie tylko w pamięci systemu — zaraz potem usuwamy oryginał
        fs::OpenOptions::new().write(true).open(&to)?.sync_all()?;
        done += file.size;
        progress(done, total);
    }
    let (copied, _) = list(dst)?;
    if copied.len() != files.len() || copied.iter().map(|f| f.size).sum::<u64>() != total {
        return Err(io::Error::other("kopia nie zgadza się z oryginałem"));
    }
    Ok(())
}

/// Przenosi dane z bieżącego folderu do `target` i zapisuje nowe ustawienie. WebView2 musi być już zamykany.
/// `progress` jest wołany tylko przy kopiowaniu (inny dysk) — na tym samym dysku to zmiana nazwy, natychmiast.
pub fn relocate(locations: &Locations, target: &Path, progress: &mut dyn FnMut(u64, u64)) -> Result<(), String> {
    let current = locations.current();
    if same(target, &current) {
        return Ok(());
    }
    locations.check(target)?;
    let (src, dst) = (current.join(PROFILE), target.join(PROFILE));
    let save = || locations.set_current(target).map_err(|e| format!("Nie udało się zapisać ustawienia: {e}"));
    if !src.exists() {
        // Nie ma czego przenosić: świeża instalacja albo dane już tam leżą
        fs::create_dir_all(target).map_err(|e| e.to_string())?;
        return save();
    }
    wait_released(&src, Duration::from_secs(20))?;
    fs::create_dir_all(target).map_err(|e| e.to_string())?;
    let force_copy = cfg!(debug_assertions) && std::env::var_os("MINDSPEN_FORCE_COPY").is_some(); // do prób
    if !force_copy && fs::rename(&src, &dst).is_ok() {
        if let Err(e) = save() {
            let _ = fs::rename(&dst, &src);
            return Err(e);
        }
    } else {
        let partial = target.join(PARTIAL);
        if partial.exists() {
            fs::remove_dir_all(&partial).map_err(|e| e.to_string())?;
        }
        let copied = copy_checked(&src, &partial, progress).and_then(|()| fs::rename(&partial, &dst)).map_err(|e| e.to_string());
        if let Err(e) = copied.and_then(|()| save()) {
            for dir in [&partial, &dst] {
                let _ = fs::remove_dir_all(dir);
            }
            let _ = fs::remove_dir(target);
            return Err(e);
        }
        let _ = fs::remove_dir_all(&src); // ustawienie już wskazuje nowe miejsce; resztka najwyżej zajmie miejsce
    }
    let _ = fs::remove_dir(&current); // tylko jeśli pusty
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Osobny klucz rejestru i katalog na każdy test.
    struct World {
        root: PathBuf,
        loc: Locations,
    }

    impl World {
        fn new(name: &str) -> Self {
            let root = std::env::temp_dir().join(format!("mindspen-test-{name}-{}", std::process::id()));
            let _ = fs::remove_dir_all(&root);
            fs::create_dir_all(&root).unwrap();
            let id = format!("app.mindspen.desktop.unittest.{name}");
            let _ = RegKey::predef(HKEY_CURRENT_USER).delete_subkey_all(format!("Software\\{id}"));
            let loc = Locations::new(&id, root.join("domyślny"));
            World { root, loc }
        }

        fn data(&self, dir: &Path) {
            let db = dir.join(PROFILE).join("Default").join("IndexedDB");
            fs::create_dir_all(&db).unwrap();
            fs::create_dir_all(dir.join(PROFILE).join("pusty")).unwrap();
            fs::write(db.join("000003.log"), vec![7u8; 200_000]).unwrap();
            fs::write(db.join("CURRENT"), "MANIFEST").unwrap();
        }

        fn has_data(&self, dir: &Path) -> bool {
            let db = dir.join(PROFILE).join("Default").join("IndexedDB");
            fs::read(db.join("000003.log")).is_ok_and(|b| b == vec![7u8; 200_000]) && dir.join(PROFILE).join("pusty").is_dir()
        }
    }

    impl Drop for World {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.root);
            let _ = RegKey::predef(HKEY_CURRENT_USER).delete_subkey_all(&self.loc.key);
        }
    }

    #[test]
    fn moves_data_and_remembers_new_place_and_back_to_default() {
        let w = World::new("move");
        let target = w.loc.target_for(&w.root.join("Zażółć gęślą"));
        w.data(&w.loc.default);
        relocate(&w.loc, &target, &mut |_, _| panic!("ten sam dysk — bez kopiowania")).unwrap();
        assert!(w.has_data(&target) && !w.loc.default.exists());
        assert!(same(&w.loc.current(), &target));
        relocate(&w.loc, &w.loc.default, &mut |_, _| {}).unwrap();
        assert!(w.has_data(&w.loc.default) && !target.exists());
        assert!(w.loc.read("DataDir").is_none());
    }

    #[test]
    fn copy_to_another_disk_is_complete_and_reports_progress() {
        let w = World::new("copy");
        w.data(&w.loc.default);
        let mut seen = Vec::new();
        copy_checked(&w.loc.default.join(PROFILE), &w.root.join("cel").join(PROFILE), &mut |d, t| seen.push((d, t))).unwrap();
        assert!(w.has_data(&w.root.join("cel")));
        assert_eq!(seen.first(), Some(&(0, 200_008)));
        assert_eq!(seen.last(), Some(&(200_008, 200_008)));
    }

    #[test]
    fn locked_files_stop_the_move_and_nothing_changes() {
        let w = World::new("locked");
        w.data(&w.loc.default);
        let file = w.loc.default.join(PROFILE).join("Default").join("IndexedDB").join("CURRENT");
        let lock = fs::OpenOptions::new().read(true).share_mode(1).open(&file).unwrap();
        assert!(wait_released(&w.loc.default.join(PROFILE), Duration::from_millis(400)).is_err());
        drop(lock);
        assert!(wait_released(&w.loc.default.join(PROFILE), Duration::from_millis(400)).is_ok());
    }

    #[test]
    fn existing_data_in_target_is_never_overwritten() {
        let w = World::new("conflict");
        let target = w.root.join(FOLDER);
        w.data(&w.loc.default);
        fs::create_dir_all(target.join(PROFILE)).unwrap();
        fs::write(target.join(PROFILE).join("inne"), "x").unwrap();
        assert!(relocate(&w.loc, &target, &mut |_, _| {}).unwrap_err().contains("są już dane"));
        assert!(w.has_data(&w.loc.default) && target.join(PROFILE).join("inne").exists());
        assert!(same(&w.loc.current(), &w.loc.default));
        // Po ponownej instalacji, gdy bieżących danych nie ma, te z wybranego folderu są po prostu używane
        fs::remove_dir_all(&w.loc.default).unwrap();
        relocate(&w.loc, &target, &mut |_, _| {}).unwrap();
        assert!(same(&w.loc.current(), &target) && target.join(PROFILE).join("inne").exists());
    }

    #[test]
    fn unsuitable_places_are_refused() {
        let w = World::new("places");
        w.data(&w.loc.default);
        for bad in ["\\\\serwer\\notatki", "Notatki", "\\Notatki", "C:"] {
            assert!(w.loc.check(&w.loc.target_for(Path::new(bad))).is_err(), "{bad}");
        }
        assert!(w.loc.check(&w.loc.default.join(PROFILE).join(FOLDER)).unwrap_err().contains("podfolderu"));
        assert!(w.loc.check(&w.loc.default).unwrap_err().contains("już są"));
        std::env::set_var("OneDriveCommercial", w.root.join("Chmura"));
        assert!(w.loc.check(&w.root.join("chmura").join(FOLDER)).unwrap_err().contains("chmura"));
        assert!(w.loc.check(&w.root.join("Chmura2").join(FOLDER)).is_ok());
        assert!(!w.root.join("Chmura2").join(FOLDER).exists()); // samo sprawdzenie nie zostawia folderu danych
    }

    #[test]
    fn own_subfolder_is_added_only_once() {
        let w = World::new("names");
        assert_eq!(w.loc.target_for(Path::new("D:\\Notatki")), Path::new("D:\\Notatki").join(FOLDER));
        assert_eq!(w.loc.target_for(Path::new("D:\\mindspen-DANE")), Path::new("D:\\mindspen-DANE"));
        assert_eq!(w.loc.target_for(&w.loc.default), w.loc.default);
    }
}
