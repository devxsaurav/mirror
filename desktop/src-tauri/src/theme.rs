use serde::Serialize;
use tauri::AppHandle;

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SystemTheme {
    pub source: String,
    pub mode: String, // "dark" | "light"
    pub glass_enabled: bool,
    pub canvas: String,
    pub rail: String,
    pub surface1: String,
    pub surface2: String,
    pub surface3: String,
    pub surface_inset: String,
    pub ink_primary: String,
    pub ink_secondary: String,
    pub ink_muted: String,
    pub accent: String,
    pub on_accent: String,
    pub accent_container: String,
    pub on_accent_container: String,
    pub tertiary: String,
    pub outline: String,
    pub outline_variant: String,
    pub error: String,
}

#[cfg(target_os = "linux")]
mod linux_impl {
    use std::collections::HashMap;
    use std::path::PathBuf;
    use std::time::{Duration, SystemTime};

    use serde::Deserialize;
    use tauri::{AppHandle, Emitter};

    use super::SystemTheme;

    #[derive(Debug, Deserialize)]
    struct CaelestiaScheme {
        #[serde(default)]
        mode: String,
        #[serde(default)]
        colours: HashMap<String, String>,
    }

    fn state_paths() -> Option<(PathBuf, PathBuf)> {
        let home = dirs::home_dir()?;
        let state = home.join(".local").join("state");
        Some((
            state.join("caelestia").join("scheme.json"),
            state.join("xlr8-glass-disabled"),
        ))
    }

    fn pick_hex(c: &HashMap<String, String>, keys: &[&str], fallback: &str) -> String {
        for key in keys {
            if let Some(raw) = c.get(*key) {
                let cleaned = raw.trim().trim_start_matches('#');
                if cleaned.len() >= 6 && cleaned[..6].chars().all(|ch| ch.is_ascii_hexdigit()) {
                    return format!("#{}", cleaned[..6].to_ascii_lowercase());
                }
            }
        }
        fallback.to_string()
    }

    pub fn load_system_theme() -> Option<SystemTheme> {
        let (scheme_path, glass_disabled_path) = state_paths()?;
        let raw = std::fs::read_to_string(&scheme_path).ok()?;
        let parsed: CaelestiaScheme = serde_json::from_str(&raw).ok()?;
        if parsed.colours.is_empty() {
            return None;
        }

        let mode = if parsed.mode.eq_ignore_ascii_case("light") {
            "light".to_string()
        } else {
            "dark".to_string()
        };
        let is_light = mode == "light";
        let glass_enabled = !glass_disabled_path.exists();
        let c = &parsed.colours;

        let default_bg = if is_light { "#f7f8fa" } else { "#121414" };
        let default_fg = if is_light { "#181a1c" } else { "#e3e2e3" };

        let canvas = pick_hex(c, &["background", "surface", "base"], default_bg);
        let rail = pick_hex(
            c,
            &["surfaceContainerLowest", "mantle", "background"],
            &canvas,
        );
        let surface1 = pick_hex(
            c,
            &["surfaceContainerLow", "surfaceContainer", "surface0"],
            &canvas,
        );
        let surface2 = pick_hex(
            c,
            &["surfaceContainer", "surfaceContainerHigh", "surface1"],
            &surface1,
        );
        let surface3 = pick_hex(
            c,
            &[
                "surfaceContainerHigh",
                "surfaceContainerHighest",
                "surface2",
            ],
            &surface2,
        );
        let surface_inset = pick_hex(c, &["surfaceContainerLowest", "crust", "background"], &rail);
        let accent_container =
            pick_hex(c, &["primaryContainer", "surfaceContainerHigh"], &surface2);

        Some(SystemTheme {
            source: "caelestia".to_string(),
            mode,
            glass_enabled,
            canvas,
            rail,
            surface1,
            surface2,
            surface3,
            surface_inset,
            ink_primary: pick_hex(c, &["onSurface", "onBackground", "text"], default_fg),
            ink_secondary: pick_hex(c, &["onSurfaceVariant", "subtext1"], "#a4a8ad"),
            ink_muted: pick_hex(c, &["outline", "subtext0"], "#777c82"),
            accent: pick_hex(c, &["primary", "surfaceTint"], "#b0cbd9"),
            on_accent: pick_hex(c, &["onPrimary", "background"], "#142228"),
            accent_container,
            on_accent_container: pick_hex(c, &["onPrimaryContainer", "onSurface"], default_fg),
            tertiary: pick_hex(c, &["tertiary", "lavender", "primary"], "#d4bfdc"),
            outline: pick_hex(c, &["outline", "subtext0"], "#8c9195"),
            outline_variant: pick_hex(c, &["outlineVariant", "surface2"], "#42484b"),
            error: pick_hex(c, &["error", "red"], "#ffb4ab"),
        })
    }

    fn mtime(path: &PathBuf) -> Option<SystemTime> {
        std::fs::metadata(path).ok()?.modified().ok()
    }

    pub fn spawn_theme_watcher(app: AppHandle) {
        let Some((scheme_path, glass_disabled_path)) = state_paths() else {
            return;
        };
        if !scheme_path.exists() {
            return;
        }
        std::thread::Builder::new()
            .name("caelestia-theme-watcher".to_string())
            .spawn(move || {
                let mut last_scheme_mtime = mtime(&scheme_path);
                let mut last_glass_disabled = glass_disabled_path.exists();
                let mut last_theme = load_system_theme();

                loop {
                    std::thread::sleep(Duration::from_millis(1000));
                    let cur_mtime = mtime(&scheme_path);
                    let cur_glass_disabled = glass_disabled_path.exists();
                    if cur_mtime != last_scheme_mtime || cur_glass_disabled != last_glass_disabled {
                        last_scheme_mtime = cur_mtime;
                        last_glass_disabled = cur_glass_disabled;
                        let next = load_system_theme();
                        if next != last_theme {
                            last_theme = next.clone();
                            if let Some(theme) = next {
                                let _ = app.emit("system-theme-changed", theme);
                            }
                        }
                    }
                }
            })
            .ok();
    }
}

#[cfg(target_os = "linux")]
pub fn load_system_theme() -> Option<SystemTheme> {
    linux_impl::load_system_theme()
}

#[cfg(not(target_os = "linux"))]
pub fn load_system_theme() -> Option<SystemTheme> {
    None
}

#[cfg(target_os = "linux")]
pub fn spawn_theme_watcher(app: AppHandle) {
    linux_impl::spawn_theme_watcher(app);
}

#[cfg(not(target_os = "linux"))]
pub fn spawn_theme_watcher(_app: AppHandle) {}
