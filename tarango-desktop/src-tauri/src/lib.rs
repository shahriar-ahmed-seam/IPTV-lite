mod pip_bridge;

use std::process::{Child, Command};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use pip_bridge::{call_bridge, BridgeRequest, BridgeResponse, PipBridgeHandle};
use serde::{Deserialize, Serialize};
use tarango_core::favorites::Favorites;
use tarango_core::guide;
use tarango_core::proxy::LocalProxy;
use tarango_core::recorder::{save_png_snapshot, RecordingStatus, RecordingSummary, StreamRecorder};
use tarango_core::repo::{
    ChannelRepository, GlobalFacets, RepoConfig, RepoStatus, VisibleChannel,
};
use tarango_core::sources::CustomSourceEntry;
use tauri::{AppHandle, Emitter, Manager, State, WebviewUrl, WebviewWindowBuilder};

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PipChannel {
    pub name: String,
    pub url: String,
    pub group: String,
    pub logo: Option<String>,
    #[serde(default)]
    pub country: String,
    pub title: String,
    pub key: String,
    pub topic: String,
    pub bangla: bool,
    pub favorite: bool,
}

impl From<VisibleChannel> for PipChannel {
    fn from(c: VisibleChannel) -> Self {
        Self {
            name: c.name,
            url: c.url,
            group: c.group,
            logo: c.logo,
            country: c.country,
            title: c.title,
            key: c.key,
            topic: c.topic,
            bangla: c.bangla,
            favorite: c.favorite,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PipSession {
    pub channels: Vec<PipChannel>,
    pub index: usize,
    pub global: bool,
    pub volume: f64,
    pub muted: bool,
    #[serde(default)]
    pub smooth_mode: Option<bool>,
}

struct AppState {
    local_repo: Arc<ChannelRepository>,
    global_repo: Arc<ChannelRepository>,
    proxy: LocalProxy,
    recorder: StreamRecorder,
    runtime: tokio::runtime::Handle,
    pip_session: Mutex<Option<PipSession>>,
    pip_bridge: Mutex<Option<Arc<PipBridgeHandle>>>,
    pip_child: Mutex<Option<Child>>,
    main_playing: Mutex<bool>,
    pip_playing: Mutex<bool>,
}

fn should_use_xwayland_pip() -> bool {
    #[cfg(target_os = "linux")]
    {
        let has_wayland = std::env::var_os("WAYLAND_DISPLAY")
            .map(|v| !v.is_empty())
            .unwrap_or(false);
        let has_x11 = std::env::var_os("DISPLAY")
            .map(|v| !v.is_empty())
            .unwrap_or(false);
        let already_x11 = std::env::var("GDK_BACKEND")
            .map(|v| v.eq_ignore_ascii_case("x11"))
            .unwrap_or(false);
        has_wayland && has_x11 && !already_x11
    }
    #[cfg(not(target_os = "linux"))]
    {
        false
    }
}

fn ensure_pip_bridge(app: &AppHandle, state: &AppState) -> Result<Arc<PipBridgeHandle>, String> {
    let mut guard = state.pip_bridge.lock().unwrap();
    if let Some(existing) = guard.as_ref() {
        return Ok(Arc::clone(existing));
    }

    let app_for_bridge = app.clone();
    let handle = PipBridgeHandle::start(move |req| {
        let Some(st) = app_for_bridge.try_state::<AppState>() else {
            return BridgeResponse::Error {
                message: "app unavailable".into(),
            };
        };
        match req {
            BridgeRequest::GetBootstrap => {
                let seq = st
                    .pip_bridge
                    .lock()
                    .unwrap()
                    .as_ref()
                    .map(|b| b.current_seq())
                    .unwrap_or(1);
                BridgeResponse::Bootstrap {
                    proxy_port: st.proxy.port,
                    session: st.pip_session.lock().unwrap().clone(),
                    seq,
                }
            }
            BridgeRequest::ToggleFavorite { url, global } => {
                let value = st.repo_for(global).toggle_favorite(&url);
                if let Some(main_win) = app_for_bridge.get_webview_window("main") {
                    let _ = main_win.emit("channels-updated", global);
                }
                BridgeResponse::Bool { value }
            }
            BridgeRequest::PlaybackSuccess { url, global } => {
                st.repo_for(global).on_playback_success(&url);
                BridgeResponse::Ok
            }
            BridgeRequest::PlaybackFailure { url, global } => {
                st.repo_for(global)
                    .on_playback_failure_with_retry(&st.runtime, &url);
                BridgeResponse::Ok
            }
            BridgeRequest::GetBackups { url, key, global } => BridgeResponse::Backups {
                channels: st
                    .repo_for(global)
                    .backups(&url, &key)
                    .into_iter()
                    .map(PipChannel::from)
                    .collect(),
            },
            BridgeRequest::PrewarmChannels { urls } => {
                st.proxy.prewarm_channels(&st.runtime, urls);
                BridgeResponse::Ok
            }
            BridgeRequest::RestoreFromPip {
                index,
                volume,
                muted,
                smooth_mode,
            } => {
                let restored = {
                    let mut s_guard = st.pip_session.lock().unwrap();
                    s_guard.take().map(|mut s| {
                        s.index = index;
                        s.volume = volume;
                        s.muted = muted;
                        if smooth_mode.is_some() {
                            s.smooth_mode = smooth_mode;
                        }
                        s
                    })
                };
                *st.pip_playing.lock().unwrap() = false;
                if restored.is_some() {
                    *st.main_playing.lock().unwrap() = true;
                }
                st.sync_playback_pause();
                if let Some(main_win) = app_for_bridge.get_webview_window("main") {
                    let _ = main_win.unminimize();
                    let _ = main_win.set_focus();
                    if let Some(session) = restored {
                        let _ = main_win.emit("pip-restore", session);
                    }
                }
                BridgeResponse::Ok
            }
            BridgeRequest::ClosePip => {
                *st.pip_session.lock().unwrap() = None;
                *st.pip_playing.lock().unwrap() = false;
                st.sync_playback_pause();
                if let Some(main_win) = app_for_bridge.get_webview_window("main") {
                    let _ = main_win.emit("pip-closed", ());
                }
                BridgeResponse::Ok
            }
            BridgeRequest::MinimizeMainWindow => {
                if let Some(main_win) = app_for_bridge.get_webview_window("main") {
                    let _ = main_win.minimize();
                }
                BridgeResponse::Ok
            }
            BridgeRequest::WaitEvent { .. } => BridgeResponse::EventNoop,
        }
    })
    .map_err(|e| e.to_string())?;

    let arc = Arc::new(handle);
    *guard = Some(Arc::clone(&arc));
    Ok(arc)
}

fn spawn_pip_child_watcher(app_handle: AppHandle) {
    std::thread::Builder::new()
        .name("tarango-pip-watch".into())
        .spawn(move || loop {
            std::thread::sleep(Duration::from_millis(250));
            let Some(st) = app_handle.try_state::<AppState>() else {
                break;
            };
            let exited = {
                let mut child_guard = st.pip_child.lock().unwrap();
                match child_guard.as_mut() {
                    None => true,
                    Some(child) => match child.try_wait() {
                        Ok(Some(_)) | Err(_) => {
                            *child_guard = None;
                            true
                        }
                        Ok(None) => false,
                    },
                }
            };
            if exited {
                let was_playing = {
                    let mut p = st.pip_playing.lock().unwrap();
                    let prev = *p;
                    *p = false;
                    prev
                };
                if was_playing {
                    *st.pip_session.lock().unwrap() = None;
                    st.sync_playback_pause();
                    if let Some(main_win) = app_handle.get_webview_window("main") {
                        let _ = main_win.emit("pip-closed", ());
                    }
                }
                break;
            }
        })
        .ok();
}

impl AppState {
    fn repo_for(&self, global: bool) -> &Arc<ChannelRepository> {
        if global {
            &self.global_repo
        } else {
            &self.local_repo
        }
    }

    fn sync_playback_pause(&self) {
        let active = *self.main_playing.lock().unwrap() || *self.pip_playing.lock().unwrap();
        self.local_repo.set_playback_active(active);
        self.global_repo.set_playback_active(active);
    }
}

#[derive(Serialize)]
struct BootstrapPayload {
    proxy_port: u16,
    tabs: Vec<&'static str>,
    global_tabs: Vec<&'static str>,
    channels: Vec<VisibleChannel>,
    status: RepoStatus,
}

#[derive(Serialize)]
struct VisiblePayload {
    channels: Vec<VisibleChannel>,
    status: RepoStatus,
    facets: Option<GlobalFacets>,
}

#[derive(Serialize)]
struct PipBootstrapPayload {
    proxy_port: u16,
    session: Option<PipSession>,
}

#[tauri::command]
fn get_bootstrap(state: State<'_, AppState>) -> BootstrapPayload {
    let channels = state.local_repo.visible(guide::ALL, "", false);
    let logos: Vec<String> = channels.iter().filter_map(|c| c.logo.clone()).collect();
    state.proxy.prefetch_logos(&state.runtime, logos);
    let status = state.local_repo.status();
    BootstrapPayload {
        proxy_port: state.proxy.port,
        tabs: guide::TABS.to_vec(),
        global_tabs: guide::GLOBAL_TABS.to_vec(),
        channels,
        status,
    }
}

#[tauri::command]
fn get_visible(
    state: State<'_, AppState>,
    tab: String,
    query: String,
    recovery: bool,
    global: bool,
    region: Option<String>,
    country: Option<String>,
) -> VisiblePayload {
    let repo = state.repo_for(global);
    let reg = region.as_deref().unwrap_or("");
    let cc = country.as_deref().unwrap_or("");
    let channels = repo.visible_filtered(&tab, &query, recovery, reg, cc);
    let logos: Vec<String> = channels.iter().filter_map(|c| c.logo.clone()).collect();
    state.proxy.prefetch_logos(&state.runtime, logos);
    let facets = if global {
        Some(repo.global_facets(reg, cc, &query, recovery))
    } else {
        None
    };
    VisiblePayload {
        channels,
        status: repo.status(),
        facets,
    }
}

#[tauri::command]
fn get_status(state: State<'_, AppState>, global: bool) -> RepoStatus {
    state.repo_for(global).status()
}

#[tauri::command]
fn set_global_mode(state: State<'_, AppState>, enabled: bool) -> RepoStatus {
    if enabled {
        state.local_repo.set_paused(&state.runtime, true);
        state.global_repo.set_paused(&state.runtime, false);
        state.global_repo.status()
    } else {
        state.global_repo.set_paused(&state.runtime, true);
        state.local_repo.set_paused(&state.runtime, false);
        state.local_repo.status()
    }
}

#[tauri::command]
fn prioritize_tab(state: State<'_, AppState>, tab: String, global: bool) {
    state.repo_for(global).prioritize(&tab);
}

#[tauri::command]
fn manual_refresh(state: State<'_, AppState>, global: bool) {
    state.repo_for(global).manual_refresh(&state.runtime);
}

#[tauri::command]
fn toggle_favorite(app: AppHandle, url: String, global: bool) -> bool {
    if let Some(state) = app.try_state::<AppState>() {
        return state.repo_for(global).toggle_favorite(&url);
    }
    if let Some(helper) = app.try_state::<PipHelperState>() {
        return match call_bridge(
            helper.port,
            &helper.token,
            BridgeRequest::ToggleFavorite { url, global },
            Duration::from_secs(5),
        ) {
            Ok(BridgeResponse::Bool { value }) => value,
            _ => false,
        };
    }
    false
}

#[tauri::command]
fn get_custom_sources(state: State<'_, AppState>) -> Vec<CustomSourceEntry> {
    state.local_repo.custom_sources()
}

#[tauri::command]
fn add_custom_source(
    state: State<'_, AppState>,
    name: String,
    url: String,
) -> Result<(), String> {
    state
        .local_repo
        .add_custom_source(&state.runtime, &name, &url)
        .map_err(|e| e.to_string())
}

#[tauri::command]
fn remove_custom_source(state: State<'_, AppState>, url: String) -> bool {
    state.local_repo.remove_custom_source(&state.runtime, &url)
}

#[tauri::command]
fn set_playback_active(state: State<'_, AppState>, active: bool) {
    *state.main_playing.lock().unwrap() = active;
    state.sync_playback_pause();
}

#[tauri::command]
fn playback_success(app: AppHandle, url: String, global: bool) {
    if let Some(state) = app.try_state::<AppState>() {
        state.repo_for(global).on_playback_success(&url);
        return;
    }
    if let Some(helper) = app.try_state::<PipHelperState>() {
        let port = helper.port;
        let token = helper.token.clone();
        std::thread::spawn(move || {
            let _ = call_bridge(
                port,
                &token,
                BridgeRequest::PlaybackSuccess { url, global },
                Duration::from_secs(3),
            );
        });
    }
}

#[tauri::command]
fn playback_failure(app: AppHandle, url: String, global: bool) {
    if let Some(state) = app.try_state::<AppState>() {
        state
            .repo_for(global)
            .on_playback_failure_with_retry(&state.runtime, &url);
        return;
    }
    if let Some(helper) = app.try_state::<PipHelperState>() {
        let port = helper.port;
        let token = helper.token.clone();
        std::thread::spawn(move || {
            let _ = call_bridge(
                port,
                &token,
                BridgeRequest::PlaybackFailure { url, global },
                Duration::from_secs(3),
            );
        });
    }
}

#[tauri::command]
fn get_backups(app: AppHandle, url: String, key: String, global: bool) -> Vec<PipChannel> {
    if let Some(state) = app.try_state::<AppState>() {
        return state
            .repo_for(global)
            .backups(&url, &key)
            .into_iter()
            .map(PipChannel::from)
            .collect();
    }
    if let Some(helper) = app.try_state::<PipHelperState>() {
        return match call_bridge(
            helper.port,
            &helper.token,
            BridgeRequest::GetBackups { url, key, global },
            Duration::from_secs(5),
        ) {
            Ok(BridgeResponse::Backups { channels }) => channels,
            _ => Vec::new(),
        };
    }
    Vec::new()
}

#[tauri::command]
fn prewarm_channels(app: AppHandle, urls: Vec<String>) {
    if let Some(state) = app.try_state::<AppState>() {
        state.proxy.prewarm_channels(&state.runtime, urls);
        return;
    }
    if let Some(helper) = app.try_state::<PipHelperState>() {
        let port = helper.port;
        let token = helper.token.clone();
        std::thread::spawn(move || {
            let _ = call_bridge(
                port,
                &token,
                BridgeRequest::PrewarmChannels { urls },
                Duration::from_secs(3),
            );
        });
    }
}

#[tauri::command]
fn start_recording(
    app: AppHandle,
    state: State<'_, AppState>,
    url: String,
    channel: String,
) -> Result<String, String> {
    let dir = app
        .path()
        .video_dir()
        .unwrap_or_else(|_| {
            app.path()
                .app_data_dir()
                .unwrap_or_else(|_| std::env::temp_dir())
        })
        .join("Tarango");
    state.recorder.start(&state.runtime, url, channel, dir)
}

#[tauri::command]
fn stop_recording(state: State<'_, AppState>) -> Option<RecordingSummary> {
    state.recorder.stop()
}

#[tauri::command]
fn get_recording_status(state: State<'_, AppState>) -> RecordingStatus {
    state.recorder.status()
}

#[tauri::command]
fn save_snapshot(
    app: AppHandle,
    channel: String,
    png_base64: String,
) -> Result<String, String> {
    let dir = app
        .path()
        .picture_dir()
        .unwrap_or_else(|_| {
            app.path()
                .app_data_dir()
                .unwrap_or_else(|_| std::env::temp_dir())
        })
        .join("Tarango");
    save_png_snapshot(&channel, &png_base64, &dir)
}

// ---------- Picture-in-Picture Pop-Up Viewer commands ----------

#[tauri::command]
fn open_pip(
    app: AppHandle,
    state: State<'_, AppState>,
    session: PipSession,
) -> Result<(), String> {
    *state.pip_session.lock().unwrap() = Some(session.clone());
    *state.main_playing.lock().unwrap() = false;
    *state.pip_playing.lock().unwrap() = true;
    state.sync_playback_pause();

    // Hybrid XWayland PiP on Linux Wayland: keep main window crisp on native Wayland
    // while running ONLY the PiP pop-up under XWayland (`GDK_BACKEND=x11`) so GNOME/Mutter
    // honors `_NET_WM_STATE_ABOVE` and keeps PiP strictly in front of every app.
    if should_use_xwayland_pip() {
        let bridge = ensure_pip_bridge(&app, &state)?;
        let already_running = {
            let mut child_guard = state.pip_child.lock().unwrap();
            match child_guard.as_mut() {
                Some(child) => match child.try_wait() {
                    Ok(None) => true,
                    _ => {
                        *child_guard = None;
                        false
                    }
                },
                None => false,
            }
        };
        if already_running {
            bridge.notify_session_updated();
            return Ok(());
        }
        let exe = std::env::current_exe().map_err(|e| e.to_string())?;
        let child = Command::new(exe)
            .arg("--pip-bridge")
            .arg(bridge.port.to_string())
            .arg(&bridge.token)
            .env("GDK_BACKEND", "x11")
            .spawn()
            .map_err(|e| e.to_string())?;
        *state.pip_child.lock().unwrap() = Some(child);
        spawn_pip_child_watcher(app.clone());
        return Ok(());
    }

    if let Some(existing) = app.get_webview_window("pip") {
        let _ = existing.unminimize();
        let _ = existing.set_focus();
        let _ = existing.set_always_on_top(true);
        let _ = existing.emit("pip-session-update", session);
        return Ok(());
    }

    let app_handle = app.clone();
    let pip_win = WebviewWindowBuilder::new(&app, "pip", WebviewUrl::App("pip.html".into()))
        .title("তরঙ্গ — মিনি প্লেয়ার")
        .inner_size(480.0, 270.0)
        .min_inner_size(280.0, 160.0)
        .resizable(true)
        .decorations(false)
        .always_on_top(true)
        .visible_on_all_workspaces(true)
        .build()
        .map_err(|e| e.to_string())?;

    pip_win.on_window_event(move |event| {
        if let tauri::WindowEvent::Destroyed = event {
            if let Some(st) = app_handle.try_state::<AppState>() {
                *st.pip_playing.lock().unwrap() = false;
                st.sync_playback_pause();
            }
            if let Some(main_win) = app_handle.get_webview_window("main") {
                let _ = main_win.emit("pip-closed", ());
            }
        }
    });

    Ok(())
}

#[tauri::command]
fn get_pip_bootstrap(app: AppHandle) -> PipBootstrapPayload {
    if let Some(state) = app.try_state::<AppState>() {
        return PipBootstrapPayload {
            proxy_port: state.proxy.port,
            session: state.pip_session.lock().unwrap().clone(),
        };
    }
    if let Some(helper) = app.try_state::<PipHelperState>() {
        return match call_bridge(
            helper.port,
            &helper.token,
            BridgeRequest::GetBootstrap,
            Duration::from_secs(5),
        ) {
            Ok(BridgeResponse::Bootstrap {
                proxy_port,
                session,
                ..
            }) => PipBootstrapPayload {
                proxy_port,
                session,
            },
            _ => PipBootstrapPayload {
                proxy_port: 0,
                session: None,
            },
        };
    }
    PipBootstrapPayload {
        proxy_port: 0,
        session: None,
    }
}

#[tauri::command]
fn restore_from_pip(
    app: AppHandle,
    index: usize,
    volume: f64,
    muted: bool,
    smooth_mode: Option<bool>,
) {
    if let Some(state) = app.try_state::<AppState>() {
        let restored = {
            let mut guard = state.pip_session.lock().unwrap();
            guard.take().map(|mut s| {
                s.index = index;
                s.volume = volume;
                s.muted = muted;
                if smooth_mode.is_some() {
                    s.smooth_mode = smooth_mode;
                }
                s
            })
        };

        *state.pip_playing.lock().unwrap() = false;
        if restored.is_some() {
            *state.main_playing.lock().unwrap() = true;
        }
        state.sync_playback_pause();

        if let Some(pip_win) = app.get_webview_window("pip") {
            let _ = pip_win.close();
        }
        if let Some(main_win) = app.get_webview_window("main") {
            let _ = main_win.unminimize();
            let _ = main_win.set_focus();
            if let Some(session) = restored {
                let _ = main_win.emit("pip-restore", session);
            }
        }
        return;
    }

    if let Some(helper) = app.try_state::<PipHelperState>() {
        helper.notified_close.store(true, Ordering::SeqCst);
        let _ = call_bridge(
            helper.port,
            &helper.token,
            BridgeRequest::RestoreFromPip {
                index,
                volume,
                muted,
                smooth_mode,
            },
            Duration::from_secs(5),
        );
        app.exit(0);
    }
}

#[tauri::command]
fn close_pip(app: AppHandle) {
    if let Some(state) = app.try_state::<AppState>() {
        *state.pip_session.lock().unwrap() = None;
        *state.pip_playing.lock().unwrap() = false;
        state.sync_playback_pause();
        if let Some(pip_win) = app.get_webview_window("pip") {
            let _ = pip_win.close();
        }
        return;
    }

    if let Some(helper) = app.try_state::<PipHelperState>() {
        if !helper.notified_close.swap(true, Ordering::SeqCst) {
            let _ = call_bridge(
                helper.port,
                &helper.token,
                BridgeRequest::ClosePip,
                Duration::from_secs(3),
            );
        }
        app.exit(0);
    }
}

#[tauri::command]
fn minimize_main_window(app: AppHandle) {
    if let Some(main_win) = app.get_webview_window("main") {
        let _ = main_win.minimize();
        return;
    }
    if let Some(helper) = app.try_state::<PipHelperState>() {
        let _ = call_bridge(
            helper.port,
            &helper.token,
            BridgeRequest::MinimizeMainWindow,
            Duration::from_secs(3),
        );
    }
}

pub fn run() {
    let runtime = tokio::runtime::Builder::new_multi_thread()
        .enable_all()
        .worker_threads(4)
        .build()
        .expect("failed to create tokio runtime");
    let rt_handle = runtime.handle().clone();

    let app = tauri::Builder::default()
        .setup(move |app| {
            let data_dir = app
                .path()
                .app_data_dir()
                .unwrap_or_else(|_| std::env::temp_dir().join("tarango"));

            let proxy = rt_handle
                .block_on(LocalProxy::start(data_dir.clone()))
                .expect("failed to start local stream proxy");

            let shared_favs = Arc::new(Mutex::new(Favorites::load(&data_dir)));

            let local_repo = ChannelRepository::with_config(
                data_dir.clone(),
                RepoConfig::local_pc(),
                Arc::clone(&shared_favs),
            );
            let global_repo = ChannelRepository::with_config(
                data_dir,
                RepoConfig::global_pc(),
                shared_favs,
            );

            let proxy_for_local = proxy.clone();
            local_repo.set_header_sink(Arc::new(move |url, hdrs| {
                proxy_for_local.register_headers(url, hdrs);
            }));
            let proxy_for_global = proxy.clone();
            global_repo.set_header_sink(Arc::new(move |url, hdrs| {
                proxy_for_global.register_headers(url, hdrs);
            }));

            let app_local = app.handle().clone();
            local_repo.set_on_update(Arc::new(move || {
                let _ = app_local.emit("channels-updated", false);
            }));
            let app_global = app.handle().clone();
            global_repo.set_on_update(Arc::new(move || {
                let _ = app_global.emit("channels-updated", true);
            }));

            local_repo.start_background(&rt_handle);
            global_repo.start_background(&rt_handle);

            app.manage(AppState {
                local_repo,
                global_repo,
                proxy,
                recorder: StreamRecorder::new(),
                runtime: rt_handle.clone(),
                pip_session: Mutex::new(None),
                pip_bridge: Mutex::new(None),
                pip_child: Mutex::new(None),
                main_playing: Mutex::new(false),
                pip_playing: Mutex::new(false),
            });
            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            get_bootstrap,
            get_visible,
            get_status,
            set_global_mode,
            prioritize_tab,
            manual_refresh,
            toggle_favorite,
            get_custom_sources,
            add_custom_source,
            remove_custom_source,
            set_playback_active,
            playback_success,
            playback_failure,
            get_backups,
            prewarm_channels,
            start_recording,
            stop_recording,
            get_recording_status,
            save_snapshot,
            open_pip,
            get_pip_bootstrap,
            restore_from_pip,
            close_pip,
            minimize_main_window,
        ])
        .build(tauri::generate_context!())
        .expect("error while building Tarango desktop application");

    app.run(move |app_handle, event| {
        if let tauri::RunEvent::Exit = event {
            if let Some(state) = app_handle.try_state::<AppState>() {
                if let Some(bridge) = state.pip_bridge.lock().unwrap().as_ref() {
                    bridge.notify_shutdown();
                }
                if let Some(mut child) = state.pip_child.lock().unwrap().take() {
                    let _ = child.kill();
                    let _ = child.wait();
                }
                let _ = state.recorder.stop();
                state.local_repo.flush_cache();
                state.global_repo.flush_cache();
            }
        }
    });
    drop(runtime);
}

// ---------- Detached XWayland PiP Helper Process (Linux Wayland Always-on-Top) ----------

struct PipHelperState {
    port: u16,
    token: String,
    notified_close: AtomicBool,
}

pub fn run_pip_helper(port: u16, token: String) {
    let mut ctx = tauri::generate_context!();
    // Do NOT create the main window in the XWayland PiP helper process.
    ctx.config_mut().app.windows.clear();

    let token_setup = token.clone();
    let app = tauri::Builder::default()
        .setup(move |app| {
            let initial_seq = match call_bridge(
                port,
                &token_setup,
                BridgeRequest::GetBootstrap,
                Duration::from_secs(5),
            ) {
                Ok(BridgeResponse::Bootstrap { seq, .. }) => seq,
                _ => 1,
            };

            app.manage(PipHelperState {
                port,
                token: token_setup.clone(),
                notified_close: AtomicBool::new(false),
            });

            let pip_data_dir = app
                .path()
                .app_data_dir()
                .unwrap_or_else(|_| std::env::temp_dir().join("tarango"))
                .join("pip_webview");
            let _ = std::fs::create_dir_all(&pip_data_dir);

            let pip_win = WebviewWindowBuilder::new(app, "pip", WebviewUrl::App("pip.html".into()))
                .title("তরঙ্গ — মিনি প্লেয়ার")
                .inner_size(480.0, 270.0)
                .min_inner_size(280.0, 160.0)
                .resizable(true)
                .decorations(false)
                .always_on_top(true)
                .visible_on_all_workspaces(true)
                .data_directory(pip_data_dir)
                .build()?;

            let _ = pip_win.set_always_on_top(true);
            let _ = pip_win.set_visible_on_all_workspaces(true);

            let app_close = app.handle().clone();
            pip_win.on_window_event(move |event| {
                if matches!(
                    event,
                    tauri::WindowEvent::CloseRequested { .. } | tauri::WindowEvent::Destroyed
                ) {
                    if let Some(st) = app_close.try_state::<PipHelperState>() {
                        if !st.notified_close.swap(true, Ordering::SeqCst) {
                            let _ = call_bridge(
                                st.port,
                                &st.token,
                                BridgeRequest::ClosePip,
                                Duration::from_secs(3),
                            );
                        }
                    }
                    app_close.exit(0);
                }
            });

            // Long-poll main process for session updates or shutdown so this helper never orphans.
            let app_watch = app.handle().clone();
            let tok_watch = token_setup;
            std::thread::Builder::new()
                .name("tarango-pip-events".into())
                .spawn(move || {
                    let mut seq = initial_seq;
                    loop {
                        match call_bridge(
                            port,
                            &tok_watch,
                            BridgeRequest::WaitEvent { after_seq: seq },
                            Duration::from_secs(25),
                        ) {
                            Ok(BridgeResponse::EventSession {
                                seq: next_seq,
                                session,
                            }) => {
                                seq = next_seq;
                                if let Some(w) = app_watch.get_webview_window("pip") {
                                    let _ = w.unminimize();
                                    let _ = w.set_focus();
                                    let _ = w.set_always_on_top(true);
                                    let _ = w.emit("pip-session-update", session);
                                }
                            }
                            Ok(BridgeResponse::EventNoop) => continue,
                            Ok(BridgeResponse::EventShutdown) | Err(_) => {
                                app_watch.exit(0);
                                break;
                            }
                            _ => continue,
                        }
                    }
                })
                .ok();

            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            get_pip_bootstrap,
            toggle_favorite,
            playback_success,
            playback_failure,
            get_backups,
            prewarm_channels,
            restore_from_pip,
            close_pip,
            minimize_main_window,
        ])
        .build(ctx)
        .expect("error while building Tarango PiP helper");

    app.run(|_, _| {});
}
