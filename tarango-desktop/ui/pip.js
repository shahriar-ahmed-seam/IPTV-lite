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
  const btnPipFav = document.getElementById('btnPipFav');
  const btnPin = document.getElementById('btnPin');
  const btnMinMain = document.getElementById('btnMinMain');
  const btnRestore = document.getElementById('btnRestore');
  const btnClose = document.getElementById('btnClose');
  const btnPrev = document.getElementById('btnPrev');
  const btnNext = document.getElementById('btnNext');
  const btnPipBufferMode = document.getElementById('btnPipBufferMode');
  const pipModeLabel = document.getElementById('pipModeLabel');
  const btnPlayPause = document.getElementById('btnPlayPause');
  const btnMute = document.getElementById('btnMute');
  const volSlider = document.getElementById('pipVolume');

  const STORAGE_SMOOTH_MODE = 'tarango_smooth_buffer_v1';
  let smoothBufferMode = true;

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
  let hasFirstFrame = false;
  let isBuffering = false;
  let userPaused = false;
  let silentReconnectCount = 0;
  let reconnectTimer = null;
  let healthyPlaySince = 0;
  let controlsTimer = null;
  let prewarmDelayTimer = null;
  let prewarmTimer = null;
  let waitingTimer = null;
  let stallWatchdogTimer = null;
  let netRetryTimer = null;
  let lastVideoTime = -1;
  let stalledSeconds = 0;
  let lastHlsActivityAt = 0;
  let zapDebounceTimer = null;
  let lastZapAt = 0;

  function bnDigits(n) {
    return String(n).replace(/[0-9]/g, (d) => String.fromCharCode(0x09E6 + Number(d)));
  }

  function loadSmoothMode() {
    try {
      const raw = localStorage.getItem(STORAGE_SMOOTH_MODE);
      smoothBufferMode = raw === null ? true : raw === 'true';
    } catch (_) {
      smoothBufferMode = true;
    }
    syncPipBufferModeUI();
  }

  function syncPipBufferModeUI() {
    if (!btnPipBufferMode || !pipModeLabel) return;
    btnPipBufferMode.classList.toggle('is-smooth', smoothBufferMode);
    btnPipBufferMode.classList.toggle('is-live', !smoothBufferMode);
    btnPipBufferMode.setAttribute('aria-pressed', String(smoothBufferMode));
    pipModeLabel.textContent = smoothBufferMode ? '২০s' : 'LIVE';
    const tip = smoothBufferMode
      ? 'স্মুথ মোড (~২০s) · লাইভে যেতে ক্লিক করুন (D)'
      : 'লাইভ মোড · স্মুথ বাফারে যেতে ক্লিক করুন (D)';
    btnPipBufferMode.title = tip;
    btnPipBufferMode.setAttribute('aria-label', tip);
  }

  function setPipSmoothMode(next, reload = true) {
    const val = !!next;
    const changed = val !== smoothBufferMode;
    smoothBufferMode = val;
    try {
      localStorage.setItem(STORAGE_SMOOTH_MODE, String(smoothBufferMode));
    } catch (_) {}
    syncPipBufferModeUI();
    if (changed && reload && current) {
      startStream(current, ++playToken, { isReconnect: true, fresh: false });
    }
  }

  function buildPipHlsConfig() {
    const timing = smoothBufferMode
      ? {
          liveSyncDuration: 20,
          liveMaxLatencyDuration: 36,
          maxLiveSyncPlaybackRate: 1.02,
          maxBufferLength: 32,
          maxMaxBufferLength: 55,
          backBufferLength: 20,
        }
      : {
          liveSyncDurationCount: 2,
          liveMaxLatencyDurationCount: 8,
          maxLiveSyncPlaybackRate: 1.05,
          maxBufferLength: 14,
          maxMaxBufferLength: 25,
          backBufferLength: 10,
        };
    return Object.assign(
      {
        enableWorker: true,
        lowLatencyMode: false,
        startLevel: -1,
        testBandwidth: false,
        capLevelToPlayerSize: false,
        startFragPrefetch: true,
        maxBufferHole: 0.6,
        highBufferWatchdogPeriod: 2,
        nudgeOffset: 0.2,
        nudgeMaxRetry: 8,
        abrEwmaDefaultEstimate: 2_500_000,
        abrBandWidthFactor: 0.85,
        abrBandWidthUpFactor: 0.7,
        abrEwmaFastLive: 3.0,
        abrEwmaSlowLive: 9.0,
        manifestLoadingTimeOut: 15000,
        levelLoadingTimeOut: 15000,
        fragLoadingTimeOut: 22000,
        manifestLoadingMaxRetry: 3,
        levelLoadingMaxRetry: 4,
        fragLoadingMaxRetry: 4,
        fragLoadingRetryDelay: 600,
      },
      timing
    );
  }

  function clampSmoothWindowLatency(hlsInst, details) {
    if (!smoothBufferMode || !hlsInst || !details || !details.live) return;
    const win = Number(details.totalduration) || 0;
    if (win <= 0) return;
    const targetDur = Math.max(2, Number(details.targetduration) || 4);
    const evictionSafety = Math.max(targetDur * 2, 6);
    const minFloor = Math.min(targetDur * 1.5, win * 0.5);
    const desiredSync = Math.min(20, Math.max(minFloor, win - evictionSafety));
    const desiredMax = Math.min(36, Math.max(desiredSync + Math.max(targetDur, 4), win - 2));
    hlsInst.config.liveSyncDuration = desiredSync;
    hlsInst.config.liveMaxLatencyDuration = desiredMax;
  }

  function proxyStreamUrl(url, opts = null) {
    if (!proxyPort) return url;
    let out = `http://127.0.0.1:${proxyPort}/stream?url=${encodeURIComponent(url)}`;
    if (opts && opts.mode) out += `&mode=${encodeURIComponent(opts.mode)}`;
    if (opts && opts.fresh) out += '&fresh=1';
    return out;
  }

  function isLikelyDirectNonHls(url) {
    if (!url) return false;
    return /\.(mp4|webm|mkv|mp3|aac|ogg|flv|ts|mpd)(\?|$)/i.test(url) || /\/udp\//i.test(url);
  }

  function syncPipFavoriteUI() {
    const isFav = !!(current && current.favorite);
    btnPipFav.classList.toggle('fav', isFav);
    btnPipFav.setAttribute('aria-pressed', String(isFav));
    btnPipFav.title = isFav ? 'পছন্দ থেকে সরান (H)' : 'পছন্দে যোগ করুন (H)';
  }

  async function togglePipFavorite() {
    if (!current || !current.url) return;
    const added = await invoke('toggle_favorite', { url: current.url, global: isGlobal });
    current.favorite = !!added;
    if (channels[index] && channels[index].url === current.url) {
      channels[index].favorite = !!added;
    }
    syncPipFavoriteUI();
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
    }, 1250);
  }

  function prewarmNeighbors() {
    if (isBuffering || channels.length < 2) return;
    const n = channels.length;
    const currentUrl = channels[index] ? channels[index].url : null;
    const urls = [];
    for (const off of [1, -1, 2]) {
      const ch = channels[(index + off + n) % n];
      if (ch && ch.url && ch.url !== currentUrl && !urls.includes(ch.url)) {
        urls.push(ch.url);
      }
    }
    if (urls.length > 0) {
      invoke('prewarm_channels', { urls }).catch(() => {});
    }
  }

  function stopPrewarmLoop() {
    clearTimeout(prewarmDelayTimer);
    prewarmDelayTimer = null;
    clearInterval(prewarmTimer);
    prewarmTimer = null;
  }

  function schedulePrewarmLoop() {
    stopPrewarmLoop();
    prewarmDelayTimer = setTimeout(() => {
      prewarmNeighbors();
      prewarmTimer = setInterval(prewarmNeighbors, 5000);
    }, 250);
  }

  function hideBuffering() {
    clearTimeout(waitingTimer);
    waitingTimer = null;
    isBuffering = false;
    if (!failed) statusEl.classList.add('hidden');
  }

  function scheduleBuffering() {
    if (failed || !hasFirstFrame) return;
    isBuffering = true;
    if (waitingTimer) return;
    waitingTimer = setTimeout(() => {
      waitingTimer = null;
      if (!failed && hasFirstFrame && isBuffering && !video.paused) {
        statusEl.textContent = 'বাফারিং হচ্ছে…';
        statusEl.classList.remove('hidden');
      }
    }, 500);
  }

  function stopStallWatchdog() {
    clearInterval(stallWatchdogTimer);
    stallWatchdogTimer = null;
    stalledSeconds = 0;
    lastVideoTime = -1;
  }

  function startStallWatchdog(token) {
    stopStallWatchdog();
    lastVideoTime = video.currentTime;
    stalledSeconds = 0;
    lastHlsActivityAt = Date.now();
    stallWatchdogTimer = setInterval(() => {
      if (failed || token !== playToken) {
        stopStallWatchdog();
        return;
      }
      if (userPaused) {
        stalledSeconds = 0;
        lastVideoTime = video.currentTime;
        return;
      }
      if (video.ended) {
        stopStallWatchdog();
        if (!reconnectStream(token)) onUnavailable(token);
        return;
      }
      if (video.paused && (hasFirstFrame || video.readyState >= 2)) {
        video.play().catch(() => {});
      }
      const nowTime = video.currentTime;
      if (nowTime > lastVideoTime + 0.05) {
        lastVideoTime = nowTime;
        stalledSeconds = 0;
        if (!healthyPlaySince) healthyPlaySince = Date.now();
        else if (silentReconnectCount > 0 && Date.now() - healthyPlaySince >= 20000) {
          silentReconnectCount = 0;
        }
        if (isBuffering) hideBuffering();
        return;
      }
      stalledSeconds += 2;
      const buf = video.buffered;
      const nudgeForwardGap = () => {
        for (let i = 0; i < buf.length; i++) {
          if (buf.start(i) > nowTime + 0.1 && buf.end(i) - buf.start(i) > 0.4) {
            try { video.currentTime = buf.start(i) + 0.1; return true; } catch (_) {}
            break;
          }
        }
        return false;
      };
      if (!hasFirstFrame) {
        if (stalledSeconds >= 6 && buf.length > 0) {
          nudgeForwardGap();
          video.play().catch(() => {});
        }
        const recentlyActive = Date.now() - lastHlsActivityAt < 8000;
        if (stalledSeconds >= (recentlyActive ? 24 : 18)) {
          stopStallWatchdog();
          if (!reconnectStream(token)) onUnavailable(token);
        }
        return;
      }
      if (stalledSeconds === 6) {
        nudgeForwardGap();
        video.play().catch(() => {});
      } else if (stalledSeconds === 10) {
        if (!nudgeForwardGap() && hls) {
          try { hls.startLoad(); } catch (_) {}
        }
        video.play().catch(() => {});
      } else if (stalledSeconds >= 16) {
        stopStallWatchdog();
        if (!reconnectStream(token)) onUnavailable(token);
      }
    }, 2000);
  }

  function cleanupTimers() {
    stopPrewarmLoop();
    stopStallWatchdog();
    clearTimeout(waitingTimer);
    waitingTimer = null;
    clearTimeout(netRetryTimer);
    netRetryTimer = null;
    clearTimeout(reconnectTimer);
    reconnectTimer = null;
    clearTimeout(zapDebounceTimer);
    backupsPromise = null;
  }

  function destroyStream(hardReset = false) {
    clearTimeout(netRetryTimer);
    netRetryTimer = null;
    clearTimeout(reconnectTimer);
    reconnectTimer = null;
    stopStallWatchdog();
    hideBuffering();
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

  function reconnectStream(token) {
    if (token !== playToken || !current) return false;
    if (healthyPlaySince > 0 && Date.now() - healthyPlaySince >= 20000) {
      silentReconnectCount = 0;
    }
    const maxAttempts = hasFirstFrame ? 4 : 2;
    if (silentReconnectCount >= maxAttempts) return false;
    silentReconnectCount++;
    healthyPlaySince = 0;
    const backoff = [300, 1100, 2200, 3500][Math.min(silentReconnectCount - 1, 3)];
    const targetCh = current;
    const nextToken = ++playToken;
    destroyStream(false);
    reconnectTimer = setTimeout(() => {
      reconnectTimer = null;
      if (nextToken !== playToken || current !== targetCh) return;
      startStream(targetCh, nextToken, { isReconnect: true, fresh: true });
    }, backoff);
    return true;
  }

  function playCurrent() {
    if (!channels.length) return;
    clearTimeout(zapDebounceTimer);
    clearTimeout(reconnectTimer);
    reconnectTimer = null;
    stopPrewarmLoop();
    silentReconnectCount = 0;
    healthyPlaySince = 0;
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
    schedulePrewarmLoop();
  }

  function startStream(ch, token = ++playToken, opts = {}) {
    const isReconnect = !!opts.isReconnect;
    if (!isReconnect) {
      silentReconnectCount = 0;
      healthyPlaySince = 0;
    }
    userPaused = false;
    failed = false;
    hasFirstFrame = false;
    current = ch;
    destroyStream(false);
    video.playbackRate = 1.0;

    titleEl.textContent = `${bnDigits(index + 1)}. ${ch.title}`;
    syncPipFavoriteUI();
    statusEl.classList.add('hidden');
    clearTimeout(waitingTimer);
    waitingTimer = setTimeout(() => {
      if (token === playToken && !hasFirstFrame && !failed) {
        statusEl.textContent = isReconnect ? 'সংযোগ পুনঃস্থাপন হচ্ছে…' : `${ch.title} চালু হচ্ছে…`;
        statusEl.classList.remove('hidden');
      }
    }, isReconnect ? 500 : 350);

    const proxiedHls = proxyStreamUrl(ch.url, { mode: 'hls', fresh: !!opts.fresh });
    const proxiedDirect = proxyStreamUrl(ch.url, { fresh: !!opts.fresh });
    const isHls = /\.m3u8?(\?|$)/i.test(ch.url) || !isLikelyDirectNonHls(ch.url);

    if (isHls && window.Hls && window.Hls.isSupported()) {
      let startedOnce = false;
      let mediaRecoveryCount = 0;
      let lastMediaRecoveryAt = 0;
      let netRecoveryCount = 0;

      hls = new window.Hls(buildPipHlsConfig());
      hls.on(window.Hls.Events.ERROR, (_e, data) => {
        if (token !== playToken || !data.fatal) return;

        const httpCode = data.response ? Number(data.response.code) : 0;
        if (
          data.details === window.Hls.ErrorDetails.MANIFEST_PARSING_ERROR ||
          (data.details === window.Hls.ErrorDetails.MANIFEST_LOAD_ERROR && httpCode === 415)
        ) {
          hls.destroy();
          hls = null;
          isDirectVideo = true;
          video.src = proxiedDirect;
          video.play().catch(() => {});
          return;
        }
        if (data.type === window.Hls.ErrorTypes.NETWORK_ERROR) {
          if (httpCode === 401 || httpCode === 403 || httpCode === 404 || httpCode === 410) {
            if (!reconnectStream(token)) onUnavailable(token);
            return;
          }
          if (netRecoveryCount < 1 && hls) {
            netRecoveryCount++;
            clearTimeout(netRetryTimer);
            netRetryTimer = setTimeout(() => {
              if (token === playToken && hls) {
                try { hls.startLoad(); } catch (_) {}
              }
            }, 500);
            return;
          }
          if (!reconnectStream(token)) onUnavailable(token);
          return;
        }
        if (data.type === window.Hls.ErrorTypes.MEDIA_ERROR) {
          const now = Date.now();
          if (now - lastMediaRecoveryAt > 12000) mediaRecoveryCount = 0;
          lastMediaRecoveryAt = now;
          mediaRecoveryCount++;
          if (mediaRecoveryCount === 1 && hls) {
            hls.recoverMediaError();
            return;
          }
          if (mediaRecoveryCount === 2 && hls) {
            hls.swapAudioCodec();
            hls.recoverMediaError();
            return;
          }
          if (!reconnectStream(token)) onUnavailable(token);
          return;
        }
        if (!reconnectStream(token)) onUnavailable(token);
      });
      hls.loadSource(proxiedHls);
      hls.attachMedia(video);
      hls.on(window.Hls.Events.MANIFEST_PARSED, () => {
        if (token !== playToken) return;
        lastHlsActivityAt = Date.now();
        video.play().catch(() => {});
      });
      hls.on(window.Hls.Events.LEVEL_UPDATED, (_ev, data) => {
        if (token !== playToken || !hls) return;
        lastHlsActivityAt = Date.now();
        clampSmoothWindowLatency(hls, data && data.details);
      });
      hls.on(window.Hls.Events.FRAG_LOADED, () => {
        if (token === playToken) lastHlsActivityAt = Date.now();
      });
      hls.on(window.Hls.Events.FRAG_BUFFERED, () => {
        if (token !== playToken) return;
        lastHlsActivityAt = Date.now();
        netRecoveryCount = 0;
        if (!startedOnce) {
          startedOnce = true;
          if (!userPaused && video.paused) video.play().catch(() => {});
        }
      });
      startStallWatchdog(token);
    } else {
      isDirectVideo = true;
      video.src = proxiedDirect;
      video.play().catch(() => {});
      startStallWatchdog(token);
    }
  }

  async function onUnavailable(token) {
    if (token !== playToken) return;
    stopStallWatchdog();
    hideBuffering();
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

  function syncVolumeUI() {
    const pct = video.muted ? 0 : Math.round(video.volume * 100);
    volSlider.value = String(pct);
    volSlider.style.setProperty('--attr-min', volSlider.min || '0');
    volSlider.style.setProperty('--attr-max', volSlider.max || '100');
    volSlider.style.setProperty('--control-value', String(pct));
    volSlider.setAttribute('aria-valuetext', `${pct}%`);
    btnMute.classList.toggle('is-muted', video.muted || pct === 0);
  }

  function applySession(session) {
    if (!session || !session.channels || !session.channels.length) return;
    if (typeof session.smooth_mode === 'boolean') {
      smoothBufferMode = session.smooth_mode;
      try {
        localStorage.setItem(STORAGE_SMOOTH_MODE, String(smoothBufferMode));
      } catch (_) {}
      syncPipBufferModeUI();
    }
    channels = session.channels;
    index = Math.max(0, Math.min(session.index || 0, channels.length - 1));
    isGlobal = !!session.global;
    lastZapAt = 0;
    video.volume = typeof session.volume === 'number' ? session.volume : 1;
    video.muted = !!session.muted;
    syncVolumeUI();
    playCurrent();
  }

  function markLiveFrame() {
    hasFirstFrame = true;
    hideBuffering();
  }

  video.addEventListener('loadeddata', markLiveFrame);
  video.addEventListener('canplay', () => { if (hasFirstFrame) hideBuffering(); });
  video.addEventListener('playing', () => {
    markLiveFrame();
    if (!healthyPlaySince) healthyPlaySince = Date.now();
    btnPlayPause.classList.remove('is-paused');
    if (current) invoke('playback_success', { url: current.url, global: isGlobal });
  });
  video.addEventListener('timeupdate', () => {
    if (isBuffering && video.currentTime > lastVideoTime + 0.05) hideBuffering();
    if (!hasFirstFrame && video.readyState >= 2) markLiveFrame();
  });
  video.addEventListener('waiting', scheduleBuffering);
  video.addEventListener('pause', () => {
    btnPlayPause.classList.add('is-paused');
    hideBuffering();
  });
  video.addEventListener('ended', () => {
    if (failed || userPaused) return;
    if (!reconnectStream(playToken)) onUnavailable(playToken);
  });
  video.addEventListener('error', () => {
    if (!hls) {
      if (!reconnectStream(playToken)) onUnavailable(playToken);
    }
  });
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

  btnPipFav.addEventListener('click', togglePipFavorite);
  btnPin.addEventListener('click', async () => {
    pinned = !pinned;
    btnPin.classList.toggle('active', pinned);
    try {
      const win = getCurrentWindow();
      await win.setAlwaysOnTop(pinned);
      await win.setVisibleOnAllWorkspaces(pinned).catch(() => {});
    } catch (_) {}
  });
  btnMinMain.addEventListener('click', () => invoke('minimize_main_window'));
  btnRestore.addEventListener('click', () => {
    cleanupTimers();
    destroyStream(true);
    invoke('restore_from_pip', {
      index,
      volume: video.volume,
      muted: video.muted,
      smoothMode: smoothBufferMode,
    });
  });
  btnClose.addEventListener('click', () => {
    cleanupTimers();
    destroyStream(true);
    invoke('close_pip');
  });
  btnPrev.addEventListener('click', prevChannel);
  btnNext.addEventListener('click', nextChannel);
  if (btnPipBufferMode) {
    btnPipBufferMode.addEventListener('click', () => setPipSmoothMode(!smoothBufferMode, true));
  }
  btnPlayPause.addEventListener('click', () => {
    if (video.paused) {
      userPaused = false;
      video.play().catch(() => {});
    } else {
      userPaused = true;
      video.pause();
    }
  });
  btnMute.addEventListener('click', () => {
    video.muted = !video.muted;
    if (!video.muted && video.volume === 0) video.volume = 0.7;
    syncVolumeUI();
  });
  volSlider.addEventListener('input', () => {
    const v = Number(volSlider.value) / 100;
    video.volume = v;
    video.muted = v === 0;
    syncVolumeUI();
  });
  syncVolumeUI();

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
      invoke('restore_from_pip', {
        index,
        volume: video.volume,
        muted: video.muted,
        smoothMode: smoothBufferMode,
      });
    } else if (e.key === 'h' || e.key === 'H' || e.key === '*') {
      e.preventDefault();
      togglePipFavorite();
    } else if (e.key === 'd' || e.key === 'D') {
      e.preventDefault();
      setPipSmoothMode(!smoothBufferMode, true);
    } else if (e.key === ' ') {
      e.preventDefault();
      if (video.paused) {
        userPaused = false;
        video.play().catch(() => {});
      } else {
        userPaused = true;
        video.pause();
      }
    } else if (e.key === 'm' || e.key === 'M') {
      e.preventDefault();
      video.muted = !video.muted;
      if (!video.muted && video.volume === 0) video.volume = 0.7;
      syncVolumeUI();
    } else if (e.key === 'ArrowUp' || e.key === '[') {
      e.preventDefault();
      prevChannel();
    } else if (e.key === 'ArrowDown' || e.key === ']') {
      e.preventDefault();
      nextChannel();
    } else if (e.key === 'ArrowLeft') {
      e.preventDefault();
      const nv = Math.max(0, Math.round(video.volume * 100) - 5);
      video.volume = nv / 100;
      video.muted = nv === 0;
      syncVolumeUI();
    } else if (e.key === 'ArrowRight') {
      e.preventDefault();
      const nv = Math.min(100, Math.round(video.volume * 100) + 5);
      video.volume = nv / 100;
      video.muted = false;
      syncVolumeUI();
    }
  });

  async function init() {
    loadSmoothMode();
    window.addEventListener('storage', (ev) => {
      if (ev.key === STORAGE_SMOOTH_MODE && ev.newValue !== null) {
        setPipSmoothMode(ev.newValue === 'true', true);
      }
    });
    const boot = await invoke('get_pip_bootstrap');
    proxyPort = boot.proxy_port;
    applySession(boot.session);
    await listen('pip-session-update', (ev) => applySession(ev.payload));
  }

  init();
})();
