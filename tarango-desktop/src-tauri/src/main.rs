#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

#[cfg(target_os = "linux")]
fn configure_linux_media_pipeline() {
    // Keep WebKitGTK's GPU Wayland DMABUF compositor 100% ENABLED (never set
    // WEBKIT_DISABLE_DMABUF_RENDERER=1, which forces slow CPU SHM blits).
    //
    // Fix video blinking/flickering/shaking on Linux (WebKitGTK 2.52 + Mesa 25 +
    // GStreamer 1.24 + Intel iHD VA-API, where `vadmabufallocator` hits an fd/object
    // size driver bug and zero-copy VA DMABuf surface reuse races the compositor,
    // especially across 4 simultaneous Multi-View streams):
    //   1. Disable ONLY GStreamer's zero-copy DMABuf video sink so frames upload
    //      cleanly via synchronized OpenGL textures (`glupload` -> `WebKitGLVideoSink`).
    //   2. Bypass GStreamer's buggy VA-API decoders (`vah264dec`, etc.) so FFmpeg's
    //      multi-threaded SIMD `avdec_h264`/`avdec_h265` decodes cleanly into the
    //      GPU OpenGL pipeline at full native frame rate with zero frame-order jitter.
    if std::env::var_os("WEBKIT_GST_DMABUF_SINK_DISABLED").is_none() {
        std::env::set_var("WEBKIT_GST_DMABUF_SINK_DISABLED", "1");
    }
    if std::env::var_os("GST_PLUGIN_FEATURE_RANK").is_none() {
        std::env::set_var(
            "GST_PLUGIN_FEATURE_RANK",
            "vah264dec:NONE,vah265dec:NONE,vaav1dec:NONE,vavp9dec:NONE,vavp8dec:NONE,vampeg2dec:NONE,vaapidecodebin:NONE,vaapih264dec:NONE,vaapih265dec:NONE",
        );
    }
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let pip_bridge = if args.len() >= 4 && args[1] == "--pip-bridge" {
        args[2]
            .parse::<u16>()
            .ok()
            .map(|port| (port, args[3].clone()))
    } else {
        None
    };

    #[cfg(target_os = "linux")]
    {
        // Force XWayland ONLY for the detached PiP helper process so GNOME/Wayland
        // compositors honor `_NET_WM_STATE_ABOVE` (true Always-on-Top above all apps)
        // while the main Tarango window stays razor-sharp on native Wayland.
        if pip_bridge.is_some() {
            std::env::set_var("GDK_BACKEND", "x11");
        }
        configure_linux_media_pipeline();
    }

    if let Some((port, token)) = pip_bridge {
        tarango_desktop_lib::run_pip_helper(port, token);
    } else {
        tarango_desktop_lib::run();
    }
}
