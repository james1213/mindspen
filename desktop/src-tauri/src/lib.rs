//! Część natywna aplikacji Windows. Cały interfejs, baza i synchronizacja to kod z `web/` (zbudowany z `--mode desktop`);
//! tutaj jest tylko to, czego strona nie potrafi: okno i ikona przy zegarze, skrót globalny, Menedżer poświadczeń,
//! otwieranie linków w przeglądarce. Druga strona tych poleceń: `web/src/platform.ts` i `web/src/ui/DesktopShell.tsx`.

use std::sync::atomic::{AtomicBool, Ordering};
use std::time::Duration;

use tauri::menu::{Menu, MenuItem, PredefinedMenuItem};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::{AppHandle, Emitter, Manager, State, WebviewWindow, WindowEvent};
use tauri_plugin_global_shortcut::{Code, GlobalShortcutExt, Modifiers, Shortcut, ShortcutState};
use tauri_plugin_window_state::StateFlags;

const MAIN: &str = "main";

/** Interfejs wczytany i nasłuchuje zdarzeń — dopiero wtedy może decydować o zamykaniu okna. */
struct FrontendReady(AtomicBool);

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

/// Refresh token w Menedżerze poświadczeń Windows (api/README.md, rozdział 8).
fn credential() -> Result<keyring::Entry, String> {
    keyring::Entry::new("app.mindspen.desktop", "refresh-token").map_err(|e| e.to_string())
}

#[tauri::command(async)]
fn load_refresh_token() -> Result<Option<String>, String> {
    match credential()?.get_password() {
        Ok(token) => Ok(Some(token)),
        Err(keyring::Error::NoEntry) => Ok(None),
        Err(e) => Err(e.to_string()),
    }
}

#[tauri::command(async)]
fn save_refresh_token(token: String) -> Result<(), String> {
    credential()?.set_password(&token).map_err(|e| e.to_string())
}

#[tauri::command(async)]
fn clear_refresh_token() -> Result<(), String> {
    match credential()?.delete_credential() {
        Ok(()) | Err(keyring::Error::NoEntry) => Ok(()),
        Err(e) => Err(e.to_string()),
    }
}

// ------------------------------------------------------------------ start

pub fn run() {
    // Win+Alt+N, a nie Ctrl+Alt+N: na polskiej klawiaturze Ctrl+Alt to AltGr, więc skrót zabrałby literę „ń”
    let shortcut = Shortcut::new(Some(Modifiers::SUPER | Modifiers::ALT), Code::KeyN);

    tauri::Builder::default()
        // Drugie uruchomienie pokazuje działającą już aplikację (musi być pierwszą wtyczką)
        .plugin(tauri_plugin_single_instance::init(|app, _args, _cwd| show(app)))
        // Rozmiar i położenie okna — bez widoczności: aplikacja zakończona z ukrytym oknem ma wystartować z widocznym
        .plugin(tauri_plugin_window_state::Builder::default().with_state_flags(StateFlags::all() & !StateFlags::VISIBLE).build())
        .plugin(
            tauri_plugin_global_shortcut::Builder::new()
                .with_handler(move |app, pressed, event| {
                    if *pressed == shortcut && event.state() == ShortcutState::Pressed {
                        new_note(app);
                    }
                })
                .build(),
        )
        .manage(FrontendReady(AtomicBool::new(false)))
        .invoke_handler(tauri::generate_handler![
            frontend_ready, hide_window, quit, open_url, load_refresh_token, save_refresh_token, clear_refresh_token
        ])
        .setup(move |app| {
            // Skrót może już zajmować inny program — aplikacja działa wtedy bez niego
            let has_shortcut = app.global_shortcut().register(shortcut).is_ok();
            let new_label = if has_shortcut { "Nowa notatka\tWin+Alt+N" } else { "Nowa notatka" };
            let menu = Menu::with_items(
                app,
                &[
                    &MenuItem::with_id(app, "open", "Otwórz", true, None::<&str>)?,
                    &MenuItem::with_id(app, "new", new_label, true, None::<&str>)?,
                    &PredefinedMenuItem::separator(app)?,
                    &MenuItem::with_id(app, "quit", "Zakończ", true, None::<&str>)?,
                ],
            )?;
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
            Ok(())
        })
        .on_window_event(|window, event| {
            // O tym, co robi krzyżyk, decyduje użytkownik (DesktopShell.tsx) — o ile interfejs w ogóle działa
            if let WindowEvent::CloseRequested { api, .. } = event {
                if window.state::<FrontendReady>().0.load(Ordering::Relaxed) {
                    api.prevent_close();
                    let _ = window.emit("close-requested", ());
                }
            }
        })
        .run(tauri::generate_context!())
        .expect("nie udało się uruchomić aplikacji");
}

#[cfg(test)]
mod tests {
    use super::is_web_url;

    #[test]
    fn only_web_links_can_be_opened() {
        assert!(is_web_url("https://mindspen.com/n/1"));
        assert!(is_web_url("HTTP://example.com"));
        for bad in ["file:///C:/Windows/System32/calc.exe", "calc.exe", "ms-settings:", "javascript:alert(1)", ""] {
            assert!(!is_web_url(bad), "{bad}");
        }
    }
}
