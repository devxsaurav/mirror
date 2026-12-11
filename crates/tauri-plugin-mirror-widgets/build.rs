const COMMANDS: &[&str] = &["sync_snapshot", "reload_all"];

fn main() {
    tauri_plugin::Builder::new(COMMANDS).ios_path("ios").build();
}
