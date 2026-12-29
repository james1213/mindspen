//! Część natywna aplikacji Windows. Cały interfejs, baza i synchronizacja to kod z `web/` (zbudowany z `--mode desktop`);
//! tutaj jest tylko to, czego strona nie potrafi: okno i ikona przy zegarze, skrót globalny, Menedżer poświadczeń,
//! otwieranie linków w przeglądarce. Druga strona tych poleceń: `web/src/platform.ts` i `web/src/ui/DesktopShell.tsx`.

mod location;

use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Mutex;
use std::time::{Duration, Instant};

use location::Locations;
use serde::Serialize;

use tauri::menu::{Menu, MenuItem, PredefinedMenuItem};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::{AppHandle, Emitter, Manager, RunEvent, State, WebviewUrl, WebviewWindow, WebviewWindowBuilder, WindowEvent, Wry};
use tauri_plugin_global_shortcut::{GlobalShortcutExt, Shortcut, ShortcutState};
use tauri_plugin_window_state::StateFlags;

const MAIN: &str = "main";
const MOVING: &str = "moving";

/** Interfejs wczytany i nasłuchuje zdarzeń — dopiero wtedy może decydować o zamykaniu okna. */
struct FrontendReady(AtomicBool);

/** Trwa przenoszenie danych: główne okno jest zamknięte, a aplikacja ma działać dalej. */
struct Moving(AtomicBool);

/** Wynik ostatniego przenoszenia — interfejs odbiera go po ponownym otwarciu okna (DataFolderDialog.tsx). */
#[derive(Clone, Serialize)]
struct MoveReport {
    ok: bool,
    /** Nowy folder albo zdanie, co poszło nie tak. */
    text: String,
}
struct LastMove(Mutex<Option<MoveReport>>);

const NEW_NOTE: &str = "Nowa notatka";

/** Pozycja „Nowa notatka” w menu przy zegarze — pokazuje aktualny skrót. */
struct NewNoteItem(MenuItem<Wry>);

fn show(app: &AppHandle) {
    if let Some(window) = app.get_webview_window(MAIN) {
        let _ = window.unminimize();
        let _ = window.show();
        let _ = window.set_focus();
    }
}

fn new_note(app: &AppHandle) {
    show(app);
    let _ = app.emit("new-note", ());
}

/// Zakończenie z menu: interfejs dosyła jeszcze zmiany na serwer i woła `quit`; gdyby nie odpowiedział, kończymy sami.
fn request_quit(app: &AppHandle) {
    if !app.state::<FrontendReady>().0.load(Ordering::Relaxed) {
        return app.exit(0);
    }
    let _ = app.emit("quit-requested", ());
    let app = app.clone();
    std::thread::spawn(move || {
        std::thread::sleep(Duration::from_secs(8));
        app.exit(0);
    });
}

// ------------------------------------------------------------------ polecenia dla interfejsu

#[tauri::command]
fn frontend_ready(ready: State<FrontendReady>) {
    ready.0.store(true, Ordering::Relaxed);
}

#[tauri::command]
fn hide_window(window: WebviewWindow) -> Result<(), String> {
    window.hide().map_err(|e| e.to_string())
}

#[tauri::command]
fn quit(app: AppHandle) {
    app.exit(0);
}

/// Linki z notatek w domyślnej przeglądarce. Tylko http(s) — treść notatki nie może uruchomić programu ani pliku.
#[tauri::command]
fn open_url(url: String) -> Result<(), String> {
    if !is_web_url(&url) {
        return Err("niedozwolony adres".into());
    }
    tauri_plugin_opener::open_url(url, None::<&str>).map_err(|e| e.to_string())
}

fn is_web_url(url: &str) -> bool {
    let lower = url.trim_start().to_ascii_lowercase();
    lower.starts_with("https://") || lower.starts_with("http://")
}

/// Refresh token w Menedżerze poświadczeń Windows (api/README.md, rozdział 8), pod identyfikatorem aplikacji.
fn credential(app: &AppHandle) -> Result<keyring::Entry, String> {
    keyring::Entry::new(&app.config().identifier, "refresh-token").map_err(|e| e.to_string())
}

#[tauri::command(async)]
fn load_refresh_token(app: AppHandle) -> Result<Option<String>, String> {
    match credential(&app)?.get_password() {
        Ok(token) => Ok(Some(token)),
        Err(keyring::Error::NoEntry) => Ok(None),
        Err(e) => Err(e.to_string()),
    }
}

#[tauri::command(async)]
fn save_refresh_token(app: AppHandle, token: String) -> Result<(), String> {
    credential(&app)?.set_password(&token).map_err(|e| e.to_string())
}

#[tauri::command(async)]
fn clear_refresh_token(app: AppHandle) -> Result<(), String> {
    match credential(&app)?.delete_credential() {
        Ok(()) | Err(keyring::Error::NoEntry) => Ok(()),
        Err(e) => Err(e.to_string()),
    }
}

/// Skrót globalny nowej notatki, wybrany w interfejsie (`web/src/shortcuts.ts`); None — wyłączony. Włącza go zawsze
/// interfejs, także przy starcie, więc ustawienie jest tylko w jednym miejscu. Błąd — skrót zajmuje inny program.
#[tauri::command(async)]
fn set_new_note_shortcut(
    app: AppHandle, item: State<NewNoteItem>, shortcut: Option<String>, label: Option<String>,
) -> Result<(), String> {
    let shortcut = shortcut.map(|s| s.parse::<Shortcut>().map_err(|e| e.to_string())).transpose()?;
    let hotkeys = app.global_shortcut();
    hotkeys.unregister_all().map_err(|e| e.to_string())?;
    let _ = item.0.set_text(NEW_NOTE);
    if let Some(shortcut) = shortcut {
        hotkeys.register(shortcut).map_err(|e| e.to_string())?;
        if let Some(label) = label {
            let _ = item.0.set_text(format!("{NEW_NOTE}\t{label}"));
        }
    }
    Ok(())
}

// ------------------------------------------------------------------ folder z danymi

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct DataDirInfo {
    path: String,
    default: String,
    is_default: bool,
    bytes: u64,
}

#[tauri::command(async)]
fn data_dir_info(locations: State<Locations>) -> DataDirInfo {
    let path = locations.current();
    DataDirInfo {
        is_default: location::same(&path, &locations.default),
        bytes: location::size_of(&path),
        default: locations.default.display().to_string(),
        path: path.display().to_string(),
    }
}

#[tauri::command(async)]
fn open_data_dir(locations: State<Locations>) -> Result<(), String> {
    tauri_plugin_opener::open_path(locations.current(), None::<&str>).map_err(|e| e.to_string())
}

/// Sprawdza wskazany folder (albo pyta o niego systemowym oknem) i zwraca miejsce, w którym znalazłyby się dane.
#[tauri::command(async)]
fn choose_data_dir(window: WebviewWindow, locations: State<Locations>, path: Option<PathBuf>) -> Result<Option<PathBuf>, String> {
    let picked = path.or_else(|| {
        rfd::FileDialog::new().set_parent(&window).set_title("Gdzie trzymać notatki na tym komputerze?").pick_folder()
    });
    let Some(picked) = picked else { return Ok(None) };
    let target = locations.target_for(&picked);
    locations.check(&target)?;
    Ok(Some(target))
}

#[tauri::command(async)]
fn change_data_dir(app: AppHandle, locations: State<Locations>, path: PathBuf) -> Result<(), String> {
    let target = locations.target_for(&path);
    locations.check(&target)?;
    // Zapisane przed zaczęciem: po przerwaniu (np. brak prądu) przenoszenie dokończy następny start
    locations.set_pending(Some(&target)).map_err(|e| e.to_string())?;
    std::thread::spawn(move || {
        app.state::<Moving>().0.store(true, Ordering::SeqCst);
        app.state::<FrontendReady>().0.store(false, Ordering::SeqCst);
        if let Some(window) = app.get_webview_window(MAIN) {
            let _ = window.destroy();
        }
        finish_pending_move(&app);
        open_main(&app);
    });
    Ok(())
}

#[tauri::command]
fn take_move_report(last: State<LastMove>) -> Option<MoveReport> {
    last.0.lock().ok()?.take()
}

/// Przenosi dane do folderu wybranego w aplikacji albo w instalatorze. Nie może działać w głównym wątku: czeka na
/// zamknięcie WebView2 i pokazuje okienko z postępem (tylko przy kopiowaniu na inny dysk).
fn finish_pending_move(app: &AppHandle) {
    let locations = app.state::<Locations>();
    let Some(pending) = locations.pending() else { return };
    let target = locations.target_for(&pending);
    if !location::same(&target, &locations.current()) {
        let had_data = location::size_of(&locations.current()) > 0;
        let mut window: Option<WebviewWindow> = None;
        let mut shown = Instant::now();
        let result = location::relocate(&locations, &target, &mut |done, total| {
            if window.is_none() {
                window = moving_window(app);
            } else if shown.elapsed() < Duration::from_millis(150) && done < total {
                return;
            }
            shown = Instant::now();
            if let Some(w) = &window {
                let percent = if total == 0 { 100 } else { done * 100 / total };
                let _ = w.eval(format!("document.getElementById('bar') && (document.getElementById('bar').value = {percent})"));
                let _ = w.set_title(&format!("Mind's Pen — {percent}%"));
            }
        });
        let report = match result {
            Ok(()) if had_data => Some(MoveReport { ok: true, text: target.display().to_string() }),
            Ok(()) => None, // świeża instalacja — nie było czego przenosić
            Err(e) => Some(MoveReport { ok: false, text: e }),
        };
        if let Ok(mut last) = app.state::<LastMove>().0.lock() {
            *last = report;
        }
    }
    let _ = locations.set_pending(None);
}

/// Okienko z postępem. Ma własny, tymczasowy profil — właściwy jest właśnie kopiowany.
fn moving_window(app: &AppHandle) -> Option<WebviewWindow> {
    WebviewWindowBuilder::new(app, MOVING, WebviewUrl::App("moving.html".into()))
        .title("Mind's Pen")
        .inner_size(440.0, 170.0)
        .resizable(false)
        .minimizable(false)
        .maximizable(false)
        .center()
        .data_directory(std::env::temp_dir().join(format!("{}.przenoszenie", app.config().identifier)))
        .build()
        .ok()
}

/// Czy folder z danymi jest dostępny; gdy nie (np. odłączony dysk) — pyta, co zrobić, zamiast po cichu zacząć od pustej bazy.
fn data_dir_available(app: &AppHandle) -> bool {
    const RETRY: &str = "Spróbuj ponownie";
    const DEFAULT: &str = "Użyj domyślnego folderu";
    let locations = app.state::<Locations>();
    loop {
        let dir = locations.current();
        if location::same(&dir, &locations.default) || dir.is_dir() {
            return true;
        }
        let answer = rfd::MessageDialog::new()
            .set_level(rfd::MessageLevel::Warning)
            .set_title("Mind's Pen")
            .set_description(format!(
                "Nie ma folderu z notatkami:\n{}\n\nJeśli leży na dysku zewnętrznym, podłącz go i spróbuj ponownie.\n\n\
                 Domyślny folder zacznie od pustej bazy: notatki pobiorą się z serwera, ale zmiany, które nie zdążyły się \
                 wysłać, zostaną w brakującym folderze.",
                dir.display()
            ))
            .set_buttons(rfd::MessageButtons::YesNoCancelCustom(RETRY.into(), DEFAULT.into(), "Zakończ".into()))
            .show();
        match answer {
            rfd::MessageDialogResult::Custom(choice) if choice == RETRY => {}
            rfd::MessageDialogResult::Custom(choice) if choice == DEFAULT => {
                let _ = locations.set_current(&locations.default);
            }
            _ => return false,
        }
    }
}

/// Otwiera główne okno z profilem w wybranym folderze.
fn open_main(app: &AppHandle) {
    if !data_dir_available(app) {
        return app.exit(0);
    }
    let dir = app.state::<Locations>().current();
    let opened = app.config().app.windows.iter().find(|w| w.label == MAIN).map(|config| {
        WebviewWindowBuilder::from_config(app, config).and_then(|b| b.data_directory(dir).build())
    });
    app.state::<Moving>().0.store(false, Ordering::SeqCst);
    if let Some(window) = app.get_webview_window(MOVING) {
        let _ = window.destroy();
    }
    if !matches!(opened, Some(Ok(_))) {
        rfd::MessageDialog::new()
            .set_level(rfd::MessageLevel::Error)
            .set_title("Mind's Pen")
            .set_description("Nie udało się otworzyć okna aplikacji. Uruchom ją ponownie.")
            .show();
        app.exit(1);
    }
}

// ------------------------------------------------------------------ start

pub fn run() {
    tauri::Builder::default()
        // Drugie uruchomienie pokazuje działającą już aplikację (musi być pierwszą wtyczką)
        .plugin(tauri_plugin_single_instance::init(|app, _args, _cwd| show(app)))
        // Rozmiar i położenie okna — bez widoczności: aplikacja zakończona z ukrytym oknem ma wystartować z widocznym
        .plugin(tauri_plugin_window_state::Builder::default().with_state_flags(StateFlags::all() & !StateFlags::VISIBLE).build())
        .plugin(
            tauri_plugin_global_shortcut::Builder::new()
                .with_handler(|app, _, event| {
                    if event.state() == ShortcutState::Pressed {
                        new_note(app);
                    }
                })
                .build(),
        )
        .manage(FrontendReady(AtomicBool::new(false)))
        .manage(Moving(AtomicBool::new(false)))
        .manage(LastMove(Mutex::new(None)))
        .invoke_handler(tauri::generate_handler![
            frontend_ready, hide_window, quit, open_url, load_refresh_token, save_refresh_token, clear_refresh_token,
            data_dir_info, open_data_dir, choose_data_dir, change_data_dir, take_move_report, set_new_note_shortcut
        ])
        .setup(|app| {
            let new_item = MenuItem::with_id(app, "new", NEW_NOTE, true, None::<&str>)?;
            let menu = Menu::with_items(
                app,
                &[
                    &MenuItem::with_id(app, "open", "Otwórz", true, None::<&str>)?,
                    &new_item,
                    &PredefinedMenuItem::separator(app)?,
                    &MenuItem::with_id(app, "quit", "Zakończ", true, None::<&str>)?,
                ],
            )?;
            app.manage(NewNoteItem(new_item));
            TrayIconBuilder::with_id("tray")
                .icon(app.default_window_icon().expect("ikona z tauri.conf.json").clone())
                .tooltip("Mind's Pen")
                .menu(&menu)
                .show_menu_on_left_click(false)
                .on_menu_event(|app, event| match event.id().as_ref() {
                    "open" => show(app),
                    "new" => new_note(app),
                    "quit" => request_quit(app),
                    _ => {}
                })
                .on_tray_icon_event(|tray, event| {
                    if let TrayIconEvent::Click { button: MouseButton::Left, button_state: MouseButtonState::Up, .. } = event {
                        show(tray.app_handle());
                    }
                })
                .build(app)?;

            let locations = Locations::new(&app.config().identifier, app.path().app_local_data_dir()?);
            let has_pending = locations.pending().is_some();
            app.manage(locations);
            if has_pending {
                // Folder wybrany w instalatorze albo przerwane przenoszenie
                app.state::<Moving>().0.store(true, Ordering::SeqCst);
                let app = app.handle().clone();
                std::thread::spawn(move || {
                    finish_pending_move(&app);
                    open_main(&app);
                });
            } else {
                open_main(app.handle());
            }
            Ok(())
        })
        .on_window_event(|window, event| {
            // O tym, co robi krzyżyk, decyduje użytkownik (DesktopShell.tsx) — o ile interfejs w ogóle działa
            if let WindowEvent::CloseRequested { api, .. } = event {
                if window.label() == MOVING {
                    return api.prevent_close();
                }
                if window.state::<FrontendReady>().0.load(Ordering::Relaxed) {
                    api.prevent_close();
                    let _ = window.emit("close-requested", ());
                }
            }
        })
        .build(tauri::generate_context!())
        .expect("nie udało się uruchomić aplikacji")
        .run(|app, event| {
            // Zamknięcie ostatniego okna kończy aplikację — chyba że zamknęliśmy je sami, na czas przenoszenia danych
            if let RunEvent::ExitRequested { code: None, api, .. } = event {
                if app.state::<Moving>().0.load(Ordering::SeqCst) {
                    api.prevent_exit();
                }
            }
        });
}

#[cfg(test)]
mod tests {
    use super::{is_web_url, Shortcut};

    #[test]
    fn only_web_links_can_be_opened() {
        assert!(is_web_url("https://mindspen.com/n/1"));
        assert!(is_web_url("HTTP://example.com"));
        for bad in ["file:///C:/Windows/System32/calc.exe", "calc.exe", "ms-settings:", "javascript:alert(1)", ""] {
            assert!(!is_web_url(bad), "{bad}");
        }
    }

    /// Zapis skrótów z web/src/core/shortcuts.ts (comboForTauri) musi być zrozumiały dla wtyczki.
    #[test]
    fn shortcuts_from_the_interface_are_understood() {
        for keys in ["Super+Alt+N", "Super+Ctrl+Alt+Shift+1", "Ctrl+Shift+F5", "Ctrl+Alt+Space", "Alt+Shift+ArrowUp"] {
            assert!(keys.parse::<Shortcut>().is_ok(), "{keys}");
        }
        for key in ["-", "=", ",", ".", "/", ";", "'", "[", "]", "\\", "`"] {
            assert!(format!("Ctrl+Shift+{key}").parse::<Shortcut>().is_ok(), "{key}");
        }
    }
}
