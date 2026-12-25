/* Tarango Desktop — Resizable Always-on-Top PiP Pop-Up Viewer */
(function () {
  'use strict';

  const invoke = window.__TAURI__.core.invoke;
  const listen = window.__TAURI__.event.listen;
  const getCurrentWindow = window.__TAURI__.window.getCurrentWindow;

  const pipRoot = document.getElementById('pipRoot');
  const video = document.getElementById('pipVideo');
  const titleEl = document.getElementById('pipTitle');
  const statusEl = document.getElementById('pipStatus');
  const btnPin = document.getElementById('btnPin');
  const btnMinMain = document.getElementById('btnMinMain');
  const btnRestore = document.getElementById('btnRestore');
  const btnClose = document.getElementById('btnClose');
  const btnPrev = document.getElementById('btnPrev');
  const btnNext = document.getElementById('btnNext');
  const btnPlayPause = document.getElementById('btnPlayPause');
  const btnMute = document.getElementById('btnMute');
  const volSlider = document.getElementById('pipVolume');

  let proxyPort = 0;
  let channels = [];
  let index = 0;
  let isGlobal = false;
  let current = null;
  let backups = [];
  let hls = null;
  let pinned = true;
  let playToken = 0;
  let failed = false;
  let controlsTimer = null;

  function bnDigits(n) {
    return String(n).replace(/[0-9]/g, (d) => String.fromCharCode(0x09E6 + Number(d)));
  }

  function proxyStreamUrl(url) {
    return proxyPort ? `http://127.0.0.1:${proxyPort}/stream?url=${encodeURIComponent(url)}` : url;
  }

  async function setCursorHidden(hidden) {
    pipRoot.classList.toggle('cursor-hidden', hidden);
    try {
      await getCurrentWindow().setCursorVisible(!hidden);
    } catch (_) {}
  }

  function showControls() {
    pipRoot.classList.add('show-controls');
    setCursorHidden(false);
    clearTimeout(controlsTimer);
    controlsTimer = setTimeout(() => {
      pipRoot.classList.remove('show-controls');
      setCursorHidden(true);
    }, 2500);
  }

  function destroyStream() {
    if (hls) {
      hls.destroy();
      hls = null;
    }
    video.pause();
    video.removeAttribute('src');
    video.load();
  }

  async function playCurrent() {
    if (!channels.length) return;
    const ch = channels[index];
    try {
      backups = await invoke('get_backups', { url: ch.url, key: ch.key, global: isGlobal });
    } catch (_) {
      backups = [];
    }
    startStream(ch);
  }

  function startStream(ch) {
    const token = ++playToken;
    failed = false;
    current = ch;
    destroyStream();

    titleEl.textContent = `${bnDigits(index + 1)}. ${ch.title}`;
    statusEl.textContent = `${ch.title} চালু হচ্ছে…`;
    statusEl.classList.remove('hidden');

    const proxied = proxyStreamUrl(ch.url);
    const isHls = /\.m3u8?(\?|$)/i.test(ch.url) || !/\.(mp4|webm|mkv)(\?|$)/i.test(ch.url);

    if (isHls && window.Hls && window.Hls.isSupported()) {
      hls = new window.Hls({
        enableWorker: true,
        maxBufferLength: 16,
        backBufferLength: 8,
        manifestLoadingTimeOut: 12000,
        fragLoadingTimeOut: 12000,
      });
      hls.on(window.Hls.Events.ERROR, (_e, data) => {
        if (token !== playToken) return;
        if (data.fatal) {
          if (data.type === window.Hls.ErrorTypes.MEDIA_ERROR) {
            hls.recoverMediaError();
          } else if (data.details === window.Hls.ErrorDetails.MANIFEST_PARSING_ERROR) {
            hls.destroy();
            hls = null;
            video.src = proxied;
            video.play().catch(() => {});
          } else {
            onUnavailable(token);
          }
        }
      });
      hls.loadSource(proxied);
      hls.attachMedia(video);
      hls.on(window.Hls.Events.MANIFEST_PARSED, () => {
        if (token !== playToken) return;
        video.play().catch(() => {});
      });
    } else {
      video.src = proxied;
      video.play().catch(() => {});
    }
  }

  function onUnavailable(token) {
    if (token !== playToken) return;
    if (current) invoke('playback_failure', { url: current.url, global: isGlobal });
    if (backups.length > 0) {
      startStream(backups.shift());
      return;
    }
    failed = true;
    statusEl.textContent = 'চলছে না — আবার চেষ্টা করতে ক্লিক করুন';
    statusEl.classList.remove('hidden');
  }

  function prevChannel() {
    if (!channels.length) return;
    index = (index - 1 + channels.length) % channels.length;
    playCurrent();
  }

  function nextChannel() {
    if (!channels.length) return;
    index = (index + 1) % channels.length;
    playCurrent();
  }

  function applySession(session) {
    if (!session || !session.channels || !session.channels.length) return;
    channels = session.channels;
    index = Math.max(0, Math.min(session.index || 0, channels.length - 1));
    isGlobal = !!session.global;
    video.volume = typeof session.volume === 'number' ? session.volume : 1;
    video.muted = !!session.muted;
    volSlider.value = String(Math.round(video.volume * 100));
    btnMute.textContent = video.muted ? '🔇' : '🔊';
    playCurrent();
  }

  video.addEventListener('playing', () => {
    statusEl.classList.add('hidden');
    btnPlayPause.textContent = '❚❚';
    if (current) invoke('playback_success', { url: current.url, global: isGlobal });
  });
  video.addEventListener('waiting', () => {
    if (!failed) {
      statusEl.textContent = 'অপেক্ষা করুন…';
      statusEl.classList.remove('hidden');
    }
  });
  video.addEventListener('pause', () => { btnPlayPause.textContent = '▶'; });
  video.addEventListener('error', () => { if (!hls) onUnavailable(playToken); });
  video.addEventListener('dblclick', () => video.classList.toggle('cover'));

  statusEl.addEventListener('click', () => { if (failed) playCurrent(); });
  pipRoot.addEventListener('mousemove', showControls);
  pipRoot.addEventListener('mousedown', showControls);
  pipRoot.addEventListener('mouseleave', () => {
    clearTimeout(controlsTimer);
    pipRoot.classList.remove('show-controls');
    setCursorHidden(false);
  });
  window.addEventListener('blur', () => setCursorHidden(false));

  btnPin.addEventListener('click', async () => {
    pinned = !pinned;
    btnPin.classList.toggle('active', pinned);
    try { await getCurrentWindow().setAlwaysOnTop(pinned); } catch (_) {}
  });
  btnMinMain.addEventListener('click', () => invoke('minimize_main_window'));
  btnRestore.addEventListener('click', () => {
    destroyStream();
    invoke('restore_from_pip', { index, volume: video.volume, muted: video.muted });
  });
  btnClose.addEventListener('click', () => {
    destroyStream();
    invoke('close_pip');
  });
  btnPrev.addEventListener('click', prevChannel);
  btnNext.addEventListener('click', nextChannel);
  btnPlayPause.addEventListener('click', () => {
    if (video.paused) video.play().catch(() => {});
    else video.pause();
  });
  btnMute.addEventListener('click', () => {
    video.muted = !video.muted;
    btnMute.textContent = video.muted ? '🔇' : '🔊';
  });
  volSlider.addEventListener('input', () => {
    const v = Number(volSlider.value) / 100;
    video.volume = v;
    video.muted = v === 0;
    btnMute.textContent = video.muted ? '🔇' : '🔊';
  });

  // Desktop PiP Keyboard Shortcuts (matching README)
  document.addEventListener('keydown', (e) => {
    showControls();
    if (e.key === 'Escape') {
      e.preventDefault();
      destroyStream();
      invoke('close_pip');
    } else if (e.key === 'r' || e.key === 'R') {
      e.preventDefault();
      destroyStream();
      invoke('restore_from_pip', { index, volume: video.volume, muted: video.muted });
    } else if (e.key === ' ') {
      e.preventDefault();
      if (video.paused) video.play().catch(() => {});
      else video.pause();
    } else if (e.key === 'm' || e.key === 'M') {
      e.preventDefault();
      video.muted = !video.muted;
      btnMute.textContent = video.muted ? '🔇' : '🔊';
    } else if (e.key === 'ArrowUp' || e.key === '[') {
      e.preventDefault();
      prevChannel();
    } else if (e.key === 'ArrowDown' || e.key === ']') {
      e.preventDefault();
      nextChannel();
    } else if (e.key === 'ArrowLeft') {
      e.preventDefault();
      const nv = Math.max(0, Math.round(video.volume * 100) - 5);
      volSlider.value = String(nv);
      video.volume = nv / 100;
      video.muted = nv === 0;
      btnMute.textContent = video.muted ? '🔇' : '🔊';
    } else if (e.key === 'ArrowRight') {
      e.preventDefault();
      const nv = Math.min(100, Math.round(video.volume * 100) + 5);
      volSlider.value = String(nv);
      video.volume = nv / 100;
      video.muted = false;
      btnMute.textContent = '🔊';
    }
  });

  async function init() {
    const boot = await invoke('get_pip_bootstrap');
    proxyPort = boot.proxy_port;
    applySession(boot.session);
    await listen('pip-session-update', (ev) => applySession(ev.payload));
  }

  init();
})();
