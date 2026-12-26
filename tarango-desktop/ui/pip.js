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
  let backupsPromise = null;
  let hls = null;
  let isDirectVideo = false;
  let pinned = true;
  let playToken = 0;
  let failed = false;
  let controlsTimer = null;
  let prewarmTimer = null;
  let zapDebounceTimer = null;
  let lastZapAt = 0;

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

  function prewarmNeighbors() {
    if (channels.length < 2) return;
    const n = channels.length;
    const currentUrl = channels[index] ? channels[index].url : null;
    const urls = [];
    for (const off of [1, -1, 2, -2]) {
      const ch = channels[(index + off + n) % n];
      if (ch && ch.url && ch.url !== currentUrl && !urls.includes(ch.url)) {
        urls.push(ch.url);
      }
    }
    if (urls.length > 0) {
      invoke('prewarm_channels', { urls }).catch(() => {});
    }
  }

  function resetPrewarmLoop() {
    clearInterval(prewarmTimer);
    prewarmNeighbors();
    prewarmTimer = setInterval(prewarmNeighbors, 5000);
  }

  function cleanupTimers() {
    clearInterval(prewarmTimer);
    prewarmTimer = null;
    clearTimeout(zapDebounceTimer);
    backupsPromise = null;
  }

  function destroyStream(hardReset = false) {
    if (hls) {
      hls.destroy();
      hls = null;
    }
    if (hardReset || isDirectVideo) {
      video.pause();
      video.removeAttribute('src');
      video.load();
      isDirectVideo = false;
    }
  }

  function playCurrent() {
    if (!channels.length) return;
    clearTimeout(zapDebounceTimer);
    const ch = channels[index];
    const token = ++playToken;
    backups = [];
    backupsPromise = invoke('get_backups', { url: ch.url, key: ch.key, global: isGlobal })
      .then((list) => {
        if (token === playToken) {
          backups = Array.isArray(list) ? list : [];
        }
        return backups;
      })
      .catch(() => []);
    startStream(ch, token);
    resetPrewarmLoop();
  }

  function startStream(ch, token = ++playToken) {
    failed = false;
    current = ch;
    destroyStream(false);

    titleEl.textContent = `${bnDigits(index + 1)}. ${ch.title}`;
    statusEl.textContent = `${ch.title} চালু হচ্ছে…`;
    statusEl.classList.remove('hidden');

    const proxied = proxyStreamUrl(ch.url);
    const isHls = /\.m3u8?(\?|$)/i.test(ch.url) || !/\.(mp4|webm|mkv)(\?|$)/i.test(ch.url);

    if (isHls && window.Hls && window.Hls.isSupported()) {
      let startedOnce = false;
      hls = new window.Hls({
        enableWorker: true,
        lowLatencyMode: true,
        startLevel: 0,
        testBandwidth: false,
        startFragPrefetch: true,
        liveSyncDurationCount: 2,
        liveMaxLatencyDurationCount: 5,
        maxBufferLength: 12,
        maxMaxBufferLength: 24,
        backBufferLength: 6,
        abrEwmaDefaultEstimate: 5_000_000,
        abrEwmaFastLive: 1.5,
        abrEwmaSlowLive: 4.0,
        manifestLoadingTimeOut: 6000,
        levelLoadingTimeOut: 6000,
        fragLoadingTimeOut: 8000,
        manifestLoadingMaxRetry: 1,
        fragLoadingMaxRetry: 2,
      });
      hls.on(window.Hls.Events.ERROR, (_e, data) => {
        if (token !== playToken) return;
        if (data.fatal) {
          if (data.type === window.Hls.ErrorTypes.MEDIA_ERROR) {
            hls.recoverMediaError();
          } else if (data.details === window.Hls.ErrorDetails.MANIFEST_PARSING_ERROR) {
            hls.destroy();
            hls = null;
            isDirectVideo = true;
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
      hls.on(window.Hls.Events.FRAG_BUFFERED, () => {
        if (startedOnce || token !== playToken) return;
        startedOnce = true;
        if (video.paused) video.play().catch(() => {});
      });
    } else {
      isDirectVideo = true;
      video.src = proxied;
      video.play().catch(() => {});
    }
  }

  async function onUnavailable(token) {
    if (token !== playToken) return;
    if (current) invoke('playback_failure', { url: current.url, global: isGlobal });
    if (backups.length === 0 && backupsPromise) {
      try {
        await backupsPromise;
      } catch (_) {}
      backupsPromise = null;
      if (token !== playToken) return;
    }
    if (backups.length > 0) {
      startStream(backups.shift(), ++playToken);
      return;
    }
    failed = true;
    statusEl.textContent = 'চলছে না — আবার চেষ্টা করতে ক্লিক করুন';
    statusEl.classList.remove('hidden');
  }

  function zapChannel(delta) {
    if (!channels.length) return;
    index = (index + delta + channels.length) % channels.length;
    const ch = channels[index];
    titleEl.textContent = `${bnDigits(index + 1)}. ${ch.title}`;
    statusEl.textContent = `${ch.title} চালু হচ্ছে…`;
    statusEl.classList.remove('hidden');

    const now = Date.now();
    const elapsed = now - lastZapAt;
    lastZapAt = now;

    clearTimeout(zapDebounceTimer);
    if (elapsed > 140) {
      playCurrent();
    } else {
      zapDebounceTimer = setTimeout(() => playCurrent(), 110);
    }
  }

  function prevChannel() {
    zapChannel(-1);
  }

  function nextChannel() {
    zapChannel(1);
  }

  function applySession(session) {
    if (!session || !session.channels || !session.channels.length) return;
    channels = session.channels;
    index = Math.max(0, Math.min(session.index || 0, channels.length - 1));
    isGlobal = !!session.global;
    lastZapAt = 0;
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
    cleanupTimers();
    destroyStream(true);
    invoke('restore_from_pip', { index, volume: video.volume, muted: video.muted });
  });
  btnClose.addEventListener('click', () => {
    cleanupTimers();
    destroyStream(true);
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
      cleanupTimers();
      destroyStream(true);
      invoke('close_pip');
    } else if (e.key === 'r' || e.key === 'R') {
      e.preventDefault();
      cleanupTimers();
      destroyStream(true);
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
