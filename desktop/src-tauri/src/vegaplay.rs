use tauri::{webview::NewWindowResponse, Manager, WebviewUrl, WebviewWindowBuilder};
use url::Url;

fn allowed(url: &Url) -> bool {
    url.scheme() == "https"
        && url.host_str() == Some("vegaplay.im")
        && url.username().is_empty()
        && url.password().is_none()
        && url.port().is_none()
}

#[tauri::command]
pub async fn vegaplay_open(
    app: tauri::AppHandle,
    content_id: String,
    title: String,
) -> Result<(), String> {
    let source = mirror_core::vegaplay::player_url(&content_id)?;
    let url = Url::parse(&source).map_err(|_| "Invalid player address.")?;
    let error = |_: tauri::Error| "Couldn’t open VegaPlay. Close its window and retry.".to_owned();
    let window_title = match title.trim() {
        "" => "Mirror".to_owned(),
        title => format!("{title} · Mirror"),
    };
    if let Some(player) = app.get_webview_window("vegaplay") {
        let _ = player.set_title(&window_title);
        player.navigate(url).map_err(error)?;
        player.unminimize().map_err(error)?;
        return player.set_focus().map_err(error);
    }
    let main = app
        .get_webview_window("main")
        .ok_or("Mirror window unavailable.")?;
    // Open over the main window at its size, so the player takes the app's place on screen.
    let scale = main.scale_factor().unwrap_or(1.);
    let size = main
        .inner_size()
        .map(|s| s.to_logical::<f64>(scale))
        .ok()
        .filter(|s| s.width >= 360. && s.height >= 300.);
    let position = main.outer_position().map(|p| p.to_logical::<f64>(scale)).ok();
    let mut builder = WebviewWindowBuilder::new(&app, "vegaplay", WebviewUrl::External(url))
        .title(window_title)
        .background_color(tauri::window::Color(8, 8, 10, 255))
        .inner_size(size.map_or(1100., |s| s.width), size.map_or(700., |s| s.height))
        .min_inner_size(360., 300.)
        .parent(&main)
        .map_err(error)?
        .incognito(true)
        .on_navigation(allowed)
        .on_new_window(|_, _| NewWindowResponse::Deny)
        .on_download(|_, _| false);
    if let Some(p) = position {
        builder = builder.position(p.x, p.y);
    }
    builder.build().map_err(error)?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn restricts_player_navigation() {
        assert!(allowed(
            &Url::parse("https://vegaplay.im/watch/tt27730178").unwrap()
        ));
        for bad in [
            "https://vegaplay.im.example.com",
            "https://vegaplay.im@evil.example",
            "http://vegaplay.im",
            "https://vegaplay.im:8443",
            "tauri://localhost",
            "file:///tmp/anything",
            "javascript:alert(1)",
        ] {
            assert!(!allowed(&Url::parse(bad).unwrap()))
        }
    }
}
