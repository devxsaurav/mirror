const COMMANDS: &[&str] = &["open", "close"];

fn main() {
    tauri_plugin::Builder::new(COMMANDS).ios_path("ios").build();
}
