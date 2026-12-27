use std::sync::{Arc, Mutex};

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
struct PipChannel {
    name: String,
    url: String,
    group: String,
    logo: Option<String>,
    #[serde(default)]
    country: String,
    title: String,
    key: String,
    topic: String,
    bangla: bool,
    favorite: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
struct PipSession {
    channels: Vec<PipChannel>,
    index: usize,
    global: bool,
    volume: f64,
    muted: bool,
}

struct AppState {
    local_repo: Arc<ChannelRepository>,
    global_repo: Arc<ChannelRepository>,
    proxy: LocalProxy,
    recorder: StreamRecorder,
    runtime: tokio::runtime::Handle,
    pip_session: Mutex<Option<PipSession>>,
    main_playing: Mutex<bool>,
    pip_playing: Mutex<bool>,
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
fn toggle_favorite(state: State<'_, AppState>, url: String, global: bool) -> bool {
    state.repo_for(global).toggle_favorite(&url)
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
fn playback_success(state: State<'_, AppState>, url: String, global: bool) {
    state.repo_for(global).on_playback_success(&url);
}

#[tauri::command]
fn playback_failure(state: State<'_, AppState>, url: String, global: bool) {
    state
        .repo_for(global)
        .on_playback_failure_with_retry(&state.runtime, &url);
}

#[tauri::command]
fn get_backups(
    state: State<'_, AppState>,
    url: String,
    key: String,
    global: bool,
) -> Vec<VisibleChannel> {
    state.repo_for(global).backups(&url, &key)
}

#[tauri::command]
fn prewarm_channels(state: State<'_, AppState>, urls: Vec<String>) {
    state.proxy.prewarm_channels(&state.runtime, urls);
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

    if let Some(existing) = app.get_webview_window("pip") {
        let _ = existing.unminimize();
        let _ = existing.set_focus();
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
fn get_pip_bootstrap(state: State<'_, AppState>) -> PipBootstrapPayload {
    PipBootstrapPayload {
        proxy_port: state.proxy.port,
        session: state.pip_session.lock().unwrap().clone(),
    }
}

#[tauri::command]
fn restore_from_pip(
    app: AppHandle,
    state: State<'_, AppState>,
    index: usize,
    volume: f64,
    muted: bool,
) {
    let restored = {
        let mut guard = state.pip_session.lock().unwrap();
        guard.take().map(|mut s| {
            s.index = index;
            s.volume = volume;
            s.muted = muted;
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
}

#[tauri::command]
fn close_pip(app: AppHandle, state: State<'_, AppState>) {
    *state.pip_session.lock().unwrap() = None;
    *state.pip_playing.lock().unwrap() = false;
    state.sync_playback_pause();
    if let Some(pip_win) = app.get_webview_window("pip") {
        let _ = pip_win.close();
    }
}

#[tauri::command]
fn minimize_main_window(app: AppHandle) {
    if let Some(main_win) = app.get_webview_window("main") {
        let _ = main_win.minimize();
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
                let _ = state.recorder.stop();
                state.local_repo.flush_cache();
                state.global_repo.flush_cache();
            }
        }
    });
    drop(runtime);
}
