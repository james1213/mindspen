fn main() {
    // Opis w pliku .exe (Menedżer zadań): tauri-build zapisuje prosty apostrof jako „\'”, więc tylko tutaj — typograficzny.
    // Zmienna działa wyłącznie w tym skrypcie; nazwa instalatora i skrótów pochodzi z tauri.conf.json.
    std::env::set_var("TAURI_CONFIG", r#"{"productName":"Mind’s Pen"}"#);
    tauri_build::build()
}
