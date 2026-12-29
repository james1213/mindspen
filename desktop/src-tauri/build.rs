fn main() {
    // Opis w pliku .exe (Menedżer zadań): tauri-build zapisuje prosty apostrof jako „\'”, więc tylko tutaj — typograficzny.
    // Zmienna działa wyłącznie w tym skrypcie; nazwa instalatora i skrótów pochodzi z tauri.conf.json.
    std::env::set_var("TAURI_CONFIG", r#"{"productName":"Mind’s Pen"}"#);
    // Numer wersji jest w web/package.json — bez tego po jego zmianie zostałby stary numer we właściwościach pliku .exe
    println!("cargo:rerun-if-changed=../../web/package.json");
    tauri_build::build()
}
