//! Keyflow app core: wires the global shortcut, selection capture, AI
//! providers and the two windows (floating toolbar, settings dashboard).

pub mod ai;
pub mod capture;
pub mod context;
pub mod language;
pub mod platform;
pub mod secrets;
pub mod settings;
pub mod stats;

use ai::{AiError, CancelToken, Mode, StreamUpdate, TransformRequest};
use platform::{AppInfo, Platform};
use serde::Serialize;
use settings::Settings;
use stats::Stats;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, RwLock};
use tauri::ipc::Channel;
use tauri::menu::{Menu, MenuItem, PredefinedMenuItem};
use tauri::tray::TrayIconBuilder;
use tauri::{AppHandle, Emitter, Manager, PhysicalPosition, PhysicalSize, RunEvent, State, WebviewWindow, WindowEvent};
use tauri_plugin_autostart::ManagerExt as _;
use tauri_plugin_global_shortcut::{GlobalShortcutExt, Shortcut, ShortcutState};

/// Selections longer than this are refused (keeps latency and cost sane).
const MAX_CHARS: usize = 12_000;

#[derive(Debug, Clone, Serialize)]
pub struct SessionInfo {
    pub id: u64,
    pub text: String,
    pub words: usize,
    pub app_name: String,
    pub context: Option<context::WritingContext>,
    pub language: Option<language::Detected>,
    pub auto_mode: String,
    pub translate_target: String,
}

struct Session {
    info: SessionInfo,
    app: AppInfo,
}

#[derive(Debug, Clone, Serialize)]
#[serde(tag = "kind", rename_all = "lowercase")]
enum ToolbarPayload {
    Session(SessionInfo),
    Notice { title: String, detail: String },
}

#[derive(Clone, Serialize)]
#[serde(tag = "type", rename_all = "lowercase")]
pub enum StreamEvent {
    Delta { text: String },
    Reset,
}

pub struct AppState {
    config_dir: PathBuf,
    settings: RwLock<Settings>,
    stats: Mutex<Stats>,
    session: Mutex<Option<Session>>,
    session_counter: AtomicU64,
    generation: Arc<AtomicU64>,
    /// True while we deliberately move focus (capture/replace) so blur doesn't hide the toolbar.
    busy: AtomicBool,
    paused: AtomicBool,
    /// Cursor position (physical px) where the toolbar was opened.
    anchor: Mutex<Option<PhysicalPosition<f64>>>,
    last_replaced: Mutex<Option<AppInfo>>,
}

impl AppState {
    fn settings_path(&self) -> PathBuf {
        settings::settings_path(self.config_dir.clone())
    }
    fn stats_path(&self) -> PathBuf {
        self.config_dir.join("stats.json")
    }
    fn settings(&self) -> Settings {
        self.settings.read().unwrap().clone()
    }
}

// ---------------------------------------------------------------- shortcut flow

fn is_self(app: &AppInfo) -> bool {
    app.handle == std::process::id() as i64
        || app.name.to_lowercase().contains("keyflow")
        || app.id.to_lowercase().contains("app.keyflow")
}

fn notice(app: &AppHandle, title: &str, detail: &str) {
    show_toolbar(app, ToolbarPayload::Notice { title: title.into(), detail: detail.into() });
}

/// Runs on a worker thread when the global shortcut is pressed.
fn on_shortcut(app: AppHandle) {
    let state = app.state::<AppState>();
    if state.paused.load(Ordering::SeqCst) || state.busy.swap(true, Ordering::SeqCst) {
        return;
    }
    let _guard = BusyGuard(&state.busy);

    if let Some(tb) = app.get_webview_window("toolbar") {
        if tb.is_visible().unwrap_or(false) {
            let _ = tb.hide();
            if let Some(s) = state.session.lock().unwrap().as_ref() {
                Platform::activate(&s.app);
            }
            return;
        }
    }

    let target = Platform::frontmost_app();
    if is_self(&target) {
        return;
    }
    let settings = state.settings();

    if settings.is_excluded(&target) {
        return notice(&app, &format!("Keyflow is off in {}", target.name), "You excluded this app in Privacy settings.");
    }
    if !Platform::accessibility_trusted(false) {
        Platform::accessibility_trusted(true); // shows the macOS prompt
        open_settings_window(&app, Some("permissions"));
        return;
    }
    if settings.privacy.skip_secure_fields && Platform::focused_element_is_secure() {
        return notice(&app, "Password field", "Keyflow never reads password or secure fields.");
    }

    let text = match capture::capture_selection() {
        Ok(t) => t,
        Err(e) => return notice(&app, "Couldn't read the selection", &e.to_string()),
    };
    if text.trim().is_empty() {
        return notice(&app, "Select some text first", &format!("Then press {}.", pretty_shortcut(&settings.shortcut)));
    }
    if text.chars().count() > MAX_CHARS {
        return notice(&app, "That selection is too long", "Select up to about 2,000 words at a time.");
    }

    let info = SessionInfo {
        id: state.session_counter.fetch_add(1, Ordering::SeqCst) + 1,
        words: text.split_whitespace().count(),
        language: language::detect(&text),
        context: if settings.privacy.share_app_context { context::detect(&target) } else { None },
        app_name: target.name.clone(),
        auto_mode: settings.auto_mode.clone(),
        translate_target: settings.translate_target.clone(),
        text,
    };
    *state.session.lock().unwrap() = Some(Session { info: info.clone(), app: target });
    show_toolbar(&app, ToolbarPayload::Session(info));
}

struct BusyGuard<'a>(&'a AtomicBool);
impl Drop for BusyGuard<'_> {
    fn drop(&mut self) {
        self.0.store(false, Ordering::SeqCst);
    }
}

fn pretty_shortcut(s: &str) -> String {
    if cfg!(target_os = "macos") {
        s.replace("CommandOrControl", "⌘").replace("Cmd", "⌘").replace("Ctrl", "⌃").replace("Shift", "⇧").replace("Alt", "⌥").replace('+', "")
    } else {
        s.replace("CommandOrControl", "Ctrl")
    }
}

fn show_toolbar(app: &AppHandle, payload: ToolbarPayload) {
    let Some(tb) = app.get_webview_window("toolbar") else { return };
    let state = app.state::<AppState>();
    let cursor = app.cursor_position().ok();
    *state.anchor.lock().unwrap() = cursor;
    let _ = tb.emit("toolbar:show", payload);
    position_toolbar(app, &tb, None);
    let _ = tb.show();
    let _ = tb.set_focus();
}

/// Place the toolbar just below the cursor, or above it near the screen bottom.
fn position_toolbar(app: &AppHandle, tb: &WebviewWindow, size: Option<PhysicalSize<u32>>) {
    let state = app.state::<AppState>();
    let Some(anchor) = *state.anchor.lock().unwrap() else {
        let _ = tb.center();
        return;
    };
    let size = size.or_else(|| tb.outer_size().ok()).unwrap_or(PhysicalSize::new(480, 64));
    let monitor = app
        .monitor_from_point(anchor.x, anchor.y)
        .ok()
        .flatten()
        .or_else(|| tb.current_monitor().ok().flatten());
    let (mx, my, mw, mh, scale) = match &monitor {
        Some(m) => {
            let wa = m.work_area();
            (wa.position.x as f64, wa.position.y as f64, wa.size.width as f64, wa.size.height as f64, m.scale_factor())
        }
        None => (0.0, 0.0, 1920.0, 1080.0, 1.0),
    };
    let (w, h) = (size.width as f64, size.height as f64);
    let mut x = anchor.x - 28.0 * scale;
    let mut y = anchor.y + 14.0 * scale;
    if y + h > my + mh {
        y = anchor.y - h - 10.0 * scale;
    }
    x = x.clamp(mx + 4.0, (mx + mw - w - 4.0).max(mx));
    y = y.clamp(my + 4.0, (my + mh - h - 4.0).max(my));
    let _ = tb.set_position(PhysicalPosition::new(x.round() as i32, y.round() as i32));
}

fn hide_toolbar(app: &AppHandle) {
    if let Some(tb) = app.get_webview_window("toolbar") {
        let _ = tb.hide();
    }
}

fn open_settings_window(app: &AppHandle, page: Option<&str>) {
    if let Some(w) = app.get_webview_window("settings") {
        if let Some(p) = page {
            let _ = w.emit("settings:navigate", p);
        }
        let _ = w.show();
        let _ = w.unminimize();
        let _ = w.set_focus();
    }
}

fn register_shortcut(app: &AppHandle, shortcut: &str) -> Result<(), String> {
    let parsed: Shortcut = shortcut.parse().map_err(|e| format!("Invalid shortcut \"{shortcut}\": {e}"))?;
    let gs = app.global_shortcut();
    let _ = gs.unregister_all();
    gs.on_shortcut(parsed, |app, _sc, event| {
        if event.state == ShortcutState::Pressed {
            let app = app.clone();
            std::thread::spawn(move || on_shortcut(app));
        }
    })
    .map_err(|e| format!("Couldn't register {shortcut}. Another app may already use it. ({e})"))
}

// ---------------------------------------------------------------- commands: toolbar

#[tauri::command]
fn current_session(state: State<'_, AppState>) -> Option<SessionInfo> {
    state.session.lock().unwrap().as_ref().map(|s| s.info.clone())
}

#[tauri::command]
async fn run_mode(
    state: State<'_, AppState>,
    mode: Mode,
    alternative_to: Option<String>,
    on_event: Channel<StreamEvent>,
) -> Result<String, String> {
    let (info, target, settings) = {
        let s = state.session.lock().unwrap();
        let s = s.as_ref().ok_or("No active selection.")?;
        (s.info.clone(), s.app.clone(), state.settings())
    };
    let cancel = CancelToken::new(state.generation.clone());
    // Per-app style beats the global default; "auto" lets the context decide.
    let style = settings
        .style_for_app(&target)
        .map(str::to_string)
        .or_else(|| Some(settings.default_style.clone()));
    let req = TransformRequest {
        mode,
        text: info.text.clone(),
        language: info.language.as_ref().filter(|l| l.confident).map(|l| l.name.clone()),
        fallback_language: Some(settings.preferred_language.clone()),
        translate_target: settings.translate_target.clone(),
        context: info.context.as_ref().map(|c| c.description.clone()),
        style,
        dictionary: settings.dictionary.clone(),
        avoid: alternative_to,
    };
    let provider = ai::provider_for(&settings.ai, secrets::get_api_key(&state.config_dir)).map_err(|e| e.to_string())?;

    let mut on_update = |u: StreamUpdate<'_>| {
        let ev = match u {
            StreamUpdate::Delta(t) => StreamEvent::Delta { text: t.to_string() },
            StreamUpdate::Reset => StreamEvent::Reset,
        };
        let _ = on_event.send(ev);
    };
    let out = provider.transform(&req, &cancel, &mut on_update).await;
    match out {
        Ok(text) => {
            if settings.privacy.collect_stats {
                let mut st = state.stats.lock().unwrap();
                st.record_run(mode.as_str());
                st.save(&state.stats_path());
            }
            Ok(ai::clean_output(&info.text, &text))
        }
        Err(AiError::Cancelled) => Err("cancelled".into()),
        Err(e) => Err(e.to_string()),
    }
}

#[tauri::command]
async fn apply_replacement(app: AppHandle, state: State<'_, AppState>, text: String) -> Result<(), String> {
    let (target, info) = {
        let s = state.session.lock().unwrap();
        let s = s.as_ref().ok_or("No active selection.")?;
        (s.app.clone(), s.info.clone())
    };
    state.generation.fetch_add(1, Ordering::SeqCst); // cancel any stream
    state.busy.store(true, Ordering::SeqCst);
    hide_toolbar(&app);
    let t2 = target.clone();
    let res = tauri::async_runtime::spawn_blocking(move || capture::replace_selection(&t2, &text))
        .await
        .map_err(|e| e.to_string())?;
    state.busy.store(false, Ordering::SeqCst);
    res.map_err(|e| e.to_string())?;

    *state.last_replaced.lock().unwrap() = Some(target);
    if state.settings().privacy.collect_stats {
        let label = info.context.as_ref().map(|c| c.label.clone()).unwrap_or(info.app_name);
        let mut st = state.stats.lock().unwrap();
        st.record_replacement(info.words, &label, stats::today());
        st.save(&state.stats_path());
    }
    Ok(())
}

#[tauri::command]
fn copy_result(app: AppHandle, state: State<'_, AppState>, text: String) -> Result<(), String> {
    capture::copy_to_clipboard(&text).map_err(|e| e.to_string())?;
    dismiss(app, state, true);
    Ok(())
}

/// Hide the toolbar; optionally hand focus back to the app the user was in.
#[tauri::command]
fn dismiss(app: AppHandle, state: State<'_, AppState>, restore_focus: bool) {
    state.generation.fetch_add(1, Ordering::SeqCst);
    hide_toolbar(&app);
    if restore_focus {
        if let Some(s) = state.session.lock().unwrap().as_ref() {
            Platform::activate(&s.app);
        }
    }
}

/// The toolbar reports its rendered size; resize and keep it next to the cursor.
#[tauri::command]
fn fit_toolbar(app: AppHandle, width: f64, height: f64) {
    if let Some(tb) = app.get_webview_window("toolbar") {
        let scale = tb.scale_factor().unwrap_or(1.0);
        let size = PhysicalSize::new((width * scale).ceil() as u32, (height * scale).ceil() as u32);
        let _ = tb.set_size(size);
        position_toolbar(&app, &tb, Some(size));
    }
}

#[tauri::command]
fn open_settings(app: AppHandle, page: Option<String>) {
    hide_toolbar(&app);
    open_settings_window(&app, page.as_deref());
}

// ---------------------------------------------------------------- commands: settings

#[derive(Serialize)]
struct Meta {
    version: String,
    os: &'static str,
    models: Vec<(String, String)>,
    accessibility: bool,
    default_shortcut: String,
}

#[tauri::command]
fn get_meta(app: AppHandle) -> Meta {
    Meta {
        version: app.package_info().version.to_string(),
        os: std::env::consts::OS,
        models: ai::anthropic::MODELS.iter().map(|(a, b)| (a.to_string(), b.to_string())).collect(),
        accessibility: Platform::accessibility_trusted(false),
        default_shortcut: settings::default_shortcut(),
    }
}

#[tauri::command]
fn get_settings(state: State<'_, AppState>) -> Settings {
    state.settings()
}

#[tauri::command]
fn save_settings(app: AppHandle, state: State<'_, AppState>, settings: Settings) -> Result<Settings, String> {
    let old = state.settings();
    if old.shortcut != settings.shortcut && !state.paused.load(Ordering::SeqCst) {
        if let Err(e) = register_shortcut(&app, &settings.shortcut) {
            let _ = register_shortcut(&app, &old.shortcut);
            return Err(e);
        }
    }
    if old.launch_at_login != settings.launch_at_login {
        let al = app.autolaunch();
        let r = if settings.launch_at_login { al.enable() } else { al.disable() };
        r.map_err(|e| format!("Couldn't change launch at login: {e}"))?;
    }
    settings.save(&state.settings_path()).map_err(|e| e.to_string())?;
    *state.settings.write().unwrap() = settings.clone();
    update_tray_shortcut_label(&app, &settings.shortcut);
    let _ = app.emit("settings:changed", &settings);
    Ok(settings)
}

#[tauri::command]
fn key_status(state: State<'_, AppState>) -> secrets::KeyStatus {
    secrets::status(&state.config_dir)
}

#[tauri::command]
fn set_api_key(state: State<'_, AppState>, key: Option<String>) -> Result<secrets::KeyStatus, String> {
    secrets::set_api_key(&state.config_dir, key.as_deref())?;
    Ok(secrets::status(&state.config_dir))
}

/// Run a tiny Fix request so the user can check their key / local model.
#[tauri::command]
async fn test_ai(state: State<'_, AppState>) -> Result<String, String> {
    let settings = state.settings();
    let provider = ai::provider_for(&settings.ai, secrets::get_api_key(&state.config_dir)).map_err(|e| e.to_string())?;
    let req = TransformRequest {
        mode: Mode::Fix,
        text: "this are a quick test of keyflow".into(),
        language: Some("English".into()),
        translate_target: settings.translate_target.clone(),
        ..Default::default()
    };
    let cancel = CancelToken::new(Arc::new(AtomicU64::new(0)));
    let start = std::time::Instant::now();
    let out = provider.transform(&req, &cancel, &mut |_| {}).await.map_err(|e| e.to_string())?;
    Ok(format!("{} ({} ms)", out.trim(), start.elapsed().as_millis()))
}

#[tauri::command]
fn get_stats(state: State<'_, AppState>) -> Stats {
    state.stats.lock().unwrap().clone()
}

#[tauri::command]
fn reset_stats(state: State<'_, AppState>) -> Stats {
    let mut st = state.stats.lock().unwrap();
    *st = Stats::default();
    st.save(&state.stats_path());
    st.clone()
}

#[tauri::command]
fn request_accessibility() -> bool {
    let ok = Platform::accessibility_trusted(true);
    if !ok {
        Platform::open_accessibility_settings();
    }
    ok
}

#[tauri::command]
fn set_paused(app: AppHandle, state: State<'_, AppState>, paused: bool) -> Result<bool, String> {
    set_paused_inner(&app, &state, paused)
}

fn set_paused_inner(app: &AppHandle, state: &AppState, paused: bool) -> Result<bool, String> {
    state.paused.store(paused, Ordering::SeqCst);
    if paused {
        let _ = app.global_shortcut().unregister_all();
    } else {
        register_shortcut(app, &state.settings().shortcut)?;
    }
    if let Some(item) = app.try_state::<TrayItems>() {
        let _ = item.pause.set_text(if paused { "Resume Keyflow" } else { "Pause Keyflow" });
    }
    let _ = app.emit("paused:changed", paused);
    Ok(paused)
}

#[tauri::command]
fn is_paused(state: State<'_, AppState>) -> bool {
    state.paused.load(Ordering::SeqCst)
}

fn undo_last(app: &AppHandle) {
    let state = app.state::<AppState>();
    let last = state.last_replaced.lock().unwrap().clone();
    if let Some(target) = last {
        std::thread::spawn(move || {
            Platform::activate(&target);
            std::thread::sleep(std::time::Duration::from_millis(180));
            let _ = Platform::send_undo();
        });
    }
}

// ---------------------------------------------------------------- tray

struct TrayItems {
    shortcut: MenuItem<tauri::Wry>,
    pause: MenuItem<tauri::Wry>,
}

fn update_tray_shortcut_label(app: &AppHandle, shortcut: &str) {
    if let Some(t) = app.try_state::<TrayItems>() {
        let _ = t.shortcut.set_text(format!("Shortcut: {}", pretty_shortcut(shortcut)));
    }
}

fn build_tray(app: &AppHandle, shortcut: &str) -> tauri::Result<()> {
    let label = MenuItem::with_id(app, "shortcut", format!("Shortcut: {}", pretty_shortcut(shortcut)), false, None::<&str>)?;
    let settings = MenuItem::with_id(app, "settings", "Settings…", true, None::<&str>)?;
    let undo = MenuItem::with_id(app, "undo", "Undo last replacement", true, None::<&str>)?;
    let pause = MenuItem::with_id(app, "pause", "Pause Keyflow", true, None::<&str>)?;
    let quit = MenuItem::with_id(app, "quit", "Quit Keyflow", true, None::<&str>)?;
    let sep = PredefinedMenuItem::separator(app)?;
    let sep2 = PredefinedMenuItem::separator(app)?;
    let menu = Menu::with_items(app, &[&label, &sep, &settings, &undo, &pause, &sep2, &quit])?;
    app.manage(TrayItems { shortcut: label, pause });

    // macOS: monochrome template glyph that adapts to the menu bar.
    // Windows/Linux: the colour app icon, which reads on light and dark taskbars.
    #[cfg(target_os = "macos")]
    let builder = TrayIconBuilder::with_id("keyflow")
        .icon_templated(tauri::image::Image::from_bytes(include_bytes!("../icons/tray.png"))?);
    #[cfg(not(target_os = "macos"))]
    let builder = TrayIconBuilder::with_id("keyflow")
        .icon(tauri::image::Image::from_bytes(include_bytes!("../icons/32x32.png"))?);
    builder
        .tooltip("Keyflow")
        .menu(&menu)
        .show_menu_on_left_click(true)
        .on_menu_event(|app, event| match event.id.as_ref() {
            "settings" => open_settings_window(app, None),
            "undo" => undo_last(app),
            "pause" => {
                let state = app.state::<AppState>();
                let now = !state.paused.load(Ordering::SeqCst);
                let _ = set_paused_inner(app, &state, now);
            }
            "quit" => app.exit(0),
            _ => {}
        })
        .build(app)?;
    Ok(())
}

// ---------------------------------------------------------------- entry point

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    let _ = env_logger::Builder::from_env(env_logger::Env::default().default_filter_or("warn")).try_init();

    tauri::Builder::default()
        .plugin(tauri_plugin_single_instance::init(|app, _args, _cwd| {
            open_settings_window(app, None);
        }))
        .plugin(tauri_plugin_global_shortcut::Builder::new().build())
        .plugin(tauri_plugin_autostart::init(tauri_plugin_autostart::MacosLauncher::LaunchAgent, None))
        .setup(|app| {
            #[cfg(target_os = "macos")]
            app.set_activation_policy(tauri::ActivationPolicy::Accessory);

            let config_dir = app.path().app_config_dir()?;
            let settings = Settings::load(&settings::settings_path(config_dir.clone()));
            let stats = Stats::load(&config_dir.join("stats.json"));
            let shortcut = settings.shortcut.clone();
            let needs_setup = !settings.onboarded
                || (settings.ai.provider == "anthropic" && secrets::get_api_key(&config_dir).is_none());
            app.manage(AppState {
                config_dir,
                settings: RwLock::new(settings),
                stats: Mutex::new(stats),
                session: Mutex::new(None),
                session_counter: AtomicU64::new(0),
                generation: Arc::new(AtomicU64::new(0)),
                busy: AtomicBool::new(false),
                paused: AtomicBool::new(false),
                anchor: Mutex::new(None),
                last_replaced: Mutex::new(None),
            });

            let handle = app.handle().clone();
            build_tray(&handle, &shortcut)?;
            if let Err(e) = register_shortcut(&handle, &shortcut) {
                log::warn!("{e}");
            }

            // Toolbar: hide when it loses focus (click elsewhere), Raycast-style.
            if let Some(tb) = app.get_webview_window("toolbar") {
                let h = handle.clone();
                tb.on_window_event(move |ev| {
                    if let WindowEvent::Focused(false) = ev {
                        let st = h.state::<AppState>();
                        if !st.busy.load(Ordering::SeqCst) {
                            st.generation.fetch_add(1, Ordering::SeqCst);
                            hide_toolbar(&h);
                        }
                    }
                });
            }
            // Settings: closing just hides; Keyflow keeps running in the tray / menu bar.
            if let Some(sw) = app.get_webview_window("settings") {
                let w = sw.clone();
                sw.on_window_event(move |ev| {
                    if let WindowEvent::CloseRequested { api, .. } = ev {
                        api.prevent_close();
                        let _ = w.hide();
                    }
                });
            }
            if needs_setup {
                open_settings_window(&handle, None);
            }
            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            current_session,
            run_mode,
            apply_replacement,
            copy_result,
            dismiss,
            fit_toolbar,
            open_settings,
            get_meta,
            get_settings,
            save_settings,
            key_status,
            set_api_key,
            test_ai,
            get_stats,
            reset_stats,
            request_accessibility,
            set_paused,
            is_paused,
        ])
        .build(tauri::generate_context!())
        .expect("error while building Keyflow")
        .run(|_app, event| {
            if let RunEvent::ExitRequested { api, code: None, .. } = event {
                api.prevent_exit(); // keep running in the background
            }
        });
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Every accelerator the settings recorder can emit must parse.
    #[test]
    fn recorder_accelerators_parse() {
        for s in ["Ctrl+Shift+Space", "Alt+Super+K", "Ctrl+Alt+Shift+Super+F12", "F8", "Super+Shift+Enter", "Ctrl+`", "Alt+/"] {
            assert!(s.parse::<Shortcut>().is_ok(), "{s} should parse");
        }
        assert!(settings::default_shortcut().parse::<Shortcut>().is_ok());
    }
}
