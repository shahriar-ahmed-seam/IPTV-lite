/* Tarango Desktop (Rust + Tauri v2) — Exact 1:1 Android UI + Global Mode + Detached PiP */
(function () {
  'use strict';

  const invoke = window.__TAURI__.core.invoke;
  const listen = window.__TAURI__.event.listen;
  const getCurrentWindow = window.__TAURI__.window.getCurrentWindow;

  const GUIDE_ALL = 'সব চ্যানেল';
  const GUIDE_FAV = 'পছন্দের';
  const GUIDE_RECENT = 'সাম্প্রতিক';
  const STORAGE_RECENT = 'tarango_recent_v1';
  const STORAGE_LAST = 'tarango_last_channel_v1';
  const STORAGE_SMOOTH_MODE = 'tarango_smooth_buffer_v1';

  const STAR_SVG = '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M12 17.27L18.18 21l-1.64-7.03L22 9.24l-7.19-.61L12 2 9.19 8.63 2 9.24l5.46 4.73L5.82 21z"/></svg>';
  const PLAY_SVG = '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M8 5.14v14l11-7-11-7z"/></svg>';

  // Crisp SF-Symbol-inspired inline SVG icons for every Local & Global category
  function categoryIconSvg(name) {
    const stroke = 'fill="none" stroke="currentColor" stroke-width="1.85" stroke-linecap="round" stroke-linejoin="round"';
    if (name === GUIDE_ALL) return `<svg viewBox="0 0 24 24" ${stroke}><rect x="3" y="4" width="18" height="13" rx="2.5"/><path d="M8 21h8M12 17v4"/></svg>`;
    if (name === GUIDE_FAV) return `<svg viewBox="0 0 24 24" ${stroke}><path d="m12 3 2.8 5.7 6.2.9-4.5 4.4 1.1 6.2L12 17.3 6.4 20.2l1.1-6.2L3 9.6l6.2-.9L12 3z"/></svg>`;
    if (name === GUIDE_RECENT) return `<svg viewBox="0 0 24 24" ${stroke}><circle cx="12" cy="12" r="9"/><path d="M12 7v5l3 2"/></svg>`;
    if (name.includes('খবর') || name.includes('সংবাদ')) return `<svg viewBox="0 0 24 24" ${stroke}><path d="M4 6a2 2 0 0 1 2-2h11a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6z"/><path d="M8 8h7M8 12h7M8 16h4"/></svg>`;
    if (name.includes('খেলা')) return `<svg viewBox="0 0 24 24" ${stroke}><path d="M8 21h8M12 17v4M6 4h12v5a6 6 0 0 1-12 0V4z"/><path d="M6 6H4a2 2 0 0 0 0 4h2M18 6h2a2 2 0 0 1 0 4h-2"/></svg>`;
    if (name.includes('সিনেমা')) return `<svg viewBox="0 0 24 24" ${stroke}><rect x="3" y="5" width="18" height="14" rx="2"/><path d="M7 5v14M17 5v14M3 9.5h4M17 9.5h4M3 14.5h4M17 14.5h4"/></svg>`;
    if (name.includes('অ্যানিমে')) return `<svg viewBox="0 0 24 24" ${stroke}><path d="m12 2.5 2.4 5.2 5.6.7-4.2 3.8 1.1 5.6L12 15l-4.9 2.8 1.1-5.6L4 8.4l5.6-.7L12 2.5z"/><circle cx="12" cy="11.5" r="2.2"/></svg>`;
    if (name.includes('সিরিজ') || name.includes('নাটক')) return `<svg viewBox="0 0 24 24" ${stroke}><rect x="3" y="4" width="18" height="16" rx="2"/><path d="m10 9 5 3-5 3V9z"/></svg>`;
    if (name.includes('বিনোদন')) return `<svg viewBox="0 0 24 24" ${stroke}><path d="m12 3 1.9 5.3L19 10l-5.1 1.7L12 17l-1.9-5.3L5 10l5.1-1.7L12 3z"/><path d="M19 16l.8 2.2L22 19l-2.2.8L19 22l-.8-2.2L16 19l2.2-.8L19 16z"/></svg>`;
    if (name.includes('শিশু') || name.includes('কার্টুন')) return `<svg viewBox="0 0 24 24" ${stroke}><circle cx="12" cy="12" r="9"/><path d="M8.5 14.5c.9 1.3 2.1 2 3.5 2s2.6-.7 3.5-2"/><circle cx="9" cy="10" r="1" fill="currentColor" stroke="none"/><circle cx="15" cy="10" r="1" fill="currentColor" stroke="none"/></svg>`;
    if (name.includes('গান') || name.includes('রেডিও')) return `<svg viewBox="0 0 24 24" ${stroke}><path d="M9 18V6l11-2v12"/><circle cx="6.5" cy="18" r="2.5"/><circle cx="17.5" cy="16" r="2.5"/></svg>`;
    if (name.includes('তথ্যচিত্র')) return `<svg viewBox="0 0 24 24" ${stroke}><circle cx="12" cy="12" r="9"/><path d="m15.5 8.5-2.1 5.6-5.6 2.1 2.1-5.6 5.6-2.1z"/></svg>`;
    if (name.includes('শিক্ষা') || name.includes('সংস্কৃতি')) return `<svg viewBox="0 0 24 24" ${stroke}><path d="M2 7l10-4 10 4-10 4-10-4z"/><path d="M6 9v6c0 1.8 2.7 3 6 3s6-1.2 6-3V9"/></svg>`;
    if (name.includes('ভ্রমণ') || name.includes('লাইফস্টাইল')) return `<svg viewBox="0 0 24 24" ${stroke}><circle cx="12" cy="12" r="9"/><path d="M3 12h18M12 3a14 14 0 0 1 0 18M12 3a14 14 0 0 0 0 18"/></svg>`;
    if (name.includes('ধর্ম') || name.includes('ইসলাম')) return `<svg viewBox="0 0 24 24" ${stroke}><path d="M19 14.5A7.5 7.5 0 1 1 9.5 5a6 6 0 0 0 9.5 9.5z"/></svg>`;
    if (name.includes('বাংলাদেশ')) return `<svg viewBox="0 0 24 24" ${stroke}><circle cx="12" cy="12" r="9"/><circle cx="11" cy="12" r="3.5" fill="currentColor" stroke="none"/></svg>`;
    if (name.includes('আঞ্চলিক')) return `<svg viewBox="0 0 24 24" ${stroke}><path d="M12 21s-6-5.3-6-10a6 6 0 1 1 12 0c0 4.7-6 10-6 10z"/><circle cx="12" cy="11" r="2"/></svg>`;
    if (name.includes('শপিং')) return `<svg viewBox="0 0 24 24" ${stroke}><path d="M6 8h12l-1 12H7L6 8z"/><path d="M9 8V6a3 3 0 0 1 6 0v2"/></svg>`;
    if (name.includes('সাধারণ')) return `<svg viewBox="0 0 24 24" ${stroke}><rect x="4" y="4" width="6.5" height="6.5" rx="1.5"/><rect x="13.5" y="4" width="6.5" height="6.5" rx="1.5"/><rect x="4" y="13.5" width="6.5" height="6.5" rx="1.5"/><rect x="13.5" y="13.5" width="6.5" height="6.5" rx="1.5"/></svg>`;
    return `<svg viewBox="0 0 24 24" ${stroke}><circle cx="12" cy="12" r="8"/><path d="M8 12h8M12 8v8"/></svg>`;
  }

  // Strip noisy quality/availability tags from display title and surface them cleanly as badges
  function parseChannelDisplay(rawTitle) {
    const raw = String(rawTitle || '').trim();
    let quality = '';
    const qualMatch = raw.match(/\((2160p|4K|1080p|1080i|720p|576p|576i|540p|480p|360p|288p|240p)\)/i);
    if (qualMatch) {
      const q = qualMatch[1].toUpperCase();
      quality = q === '2160P' ? '4K' : q.replace('P', 'p').replace('I', 'i');
    }
    const clean = raw
      .replace(/\s*\((?:2160p|4K|1080p|1080i|720p|576p|576i|540p|480p|360p|288p|240p)\)/gi, '')
      .replace(/\s*\[(?:Not 24\/7|Geo-blocked|Geo-restricted)\]/gi, '')
      .replace(/\s{2,}/g, ' ')
      .trim() || raw;
    const isHd = /^(4K|1080|720)/i.test(quality);
    return { clean, quality, isHd };
  }

  // ---------- DOM refs ----------
  const shellEl = document.getElementById('shell');
  const categoryBar = document.getElementById('categoryBar');
  const summaryEl = document.getElementById('summary');
  const summaryCountEl = document.getElementById('summaryCount');
  const summaryLiveChip = document.getElementById('summaryLiveChip');
  const summaryLiveText = document.getElementById('summaryLiveText');
  const localLogBar = document.getElementById('localLogBar');
  const localLogText = document.getElementById('localLogText');
  const globalLogBar = document.getElementById('globalLogBar');
  const globalLogText = document.getElementById('globalLogText');
  const globalFilterBar = document.getElementById('globalFilterBar');
  const regionPillsEl = document.getElementById('regionPills');
  const countryPickerWrap = document.getElementById('countryPickerWrap');
  const countryTrigger = document.getElementById('countryTrigger');
  const countryTriggerLabel = document.getElementById('countryTriggerLabel');
  const countryPopover = document.getElementById('countryPopover');
  const countrySearchInput = document.getElementById('countrySearchInput');
  const countryListEl = document.getElementById('countryList');
  const resumeBtn = document.getElementById('resumeBtn');
  const resumeLabel = document.getElementById('resumeLabel');
  const multiViewBtn = document.getElementById('multiViewBtn');
  const searchInput = document.getElementById('searchInput');
  const searchKbd = document.getElementById('searchKbd');
  const clearSearchBtn = document.getElementById('clearSearch');
  const localModeBtn = document.getElementById('localModeBtn');
  const globeBtn = document.getElementById('globeBtn');
  const moreBtn = document.getElementById('moreBtn');
  const gridEl = document.getElementById('channelGrid');
  const statusEl = document.getElementById('statusText');

  const optionsDialog = document.getElementById('optionsDialog');
  const sourcesDialog = document.getElementById('sourcesDialog');
  const shortcutsDialog = document.getElementById('shortcutsDialog');
  const sourceNameInput = document.getElementById('sourceNameInput');
  const sourceUrlInput = document.getElementById('sourceUrlInput');
  const customSourcesList = document.getElementById('customSourcesList');
  const emptyCustomText = document.getElementById('emptyCustomText');
  const addSourceBtn = document.getElementById('addSourceBtn');
  const closeSourcesBtn = document.getElementById('closeSourcesBtn');

  const playerOverlay = document.getElementById('playerOverlay');
  const playerVideo = document.getElementById('playerVideo');
  const playerBufferPill = document.getElementById('playerBufferPill');
  const channelBanner = document.getElementById('channelBanner');
  const sleepBadge = document.getElementById('sleepBadge');
  const statsHud = document.getElementById('statsHud');
  const numberEntry = document.getElementById('numberEntry');
  const playerStatus = document.getElementById('playerStatus');
  const playerNowTitle = document.getElementById('playerNowTitle');
  const btnPlayerFav = document.getElementById('btnPlayerFav');
  const btnLiveEdge = document.getElementById('btnLiveEdge');
  const liveEdgeLabel = document.getElementById('liveEdgeLabel');
  const btnBack = document.getElementById('btnBack');
  const btnRewind10 = document.getElementById('btnRewind10');
  const btnPrevCh = document.getElementById('btnPrevCh');
  const btnNextCh = document.getElementById('btnNextCh');
  const btnQuickDrawer = document.getElementById('btnQuickDrawer');
  const btnPlayPause = document.getElementById('btnPlayPause');
  const btnMute = document.getElementById('btnMute');
  const volumeSlider = document.getElementById('volumeSlider');
  const volBoostTag = document.getElementById('volBoostTag');
  const btnRecord = document.getElementById('btnRecord');
  const recTimeEl = document.getElementById('recTime');
  const btnPlayerSettings = document.getElementById('btnPlayerSettings');
  const playerSettingsMenu = document.getElementById('playerSettingsMenu');
  const bufferModeChips = document.getElementById('bufferModeChips');
  const qualitySection = document.getElementById('qualitySection');
  const qualityChips = document.getElementById('qualityChips');
  const aspectChips = document.getElementById('aspectChips');
  const sleepChips = document.getElementById('sleepChips');
  const psSnapshotBtn = document.getElementById('psSnapshotBtn');
  const psMultiViewBtn = document.getElementById('psMultiViewBtn');
  const psStatsBtn = document.getElementById('psStatsBtn');
  const psShortcutsBtn = document.getElementById('psShortcutsBtn');
  const btnPip = document.getElementById('btnPip');
  const btnFullscreen = document.getElementById('btnFullscreen');

  const quickDrawer = document.getElementById('quickDrawer');
  const qdTitle = document.getElementById('qdTitle');
  const qdClose = document.getElementById('qdClose');
  const qdSearch = document.getElementById('qdSearch');
  const qdList = document.getElementById('qdList');

  const multiViewOverlay = document.getElementById('multiViewOverlay');
  const mvBtn2 = document.getElementById('mvBtn2');
  const mvBtn4 = document.getElementById('mvBtn4');
  const mvCloseBtn = document.getElementById('mvCloseBtn');
  const mvGrid = document.getElementById('mvGrid');
  const toastEl = document.getElementById('toast');

  // ---------- App state ----------
  let proxyPort = 0;
  let localTabs = [];
  let globalTabs = [];
  let globalMode = false;
  let globalRegion = '';
  let globalCountry = '';
  let availableCountries = [];
  let countryPopoverOpen = false;
  let lastCountriesSig = '';
  let currentTab = GUIDE_ALL;
  let query = '';
  let recovery = false;
  let savedLocalState = { tab: GUIDE_ALL, query: '', recovery: false, scrollTop: 0 };
  let rows = [];
  let repoStatus = {
    scanning: false,
    offline: false,
    progress: 0,
    total_catalog: 0,
    verified_count: 0,
    favorites_empty: true,
  };

  // Keyed DOM node pool for incremental grid reconciliation without redrawing loaded tiles.
  const tileNodes = new Map();
  const RENDER_CHUNK = 160;
  let renderedLimit = RENDER_CHUNK;
  let visibleReqSeq = 0;
  let renderPending = false;
  let toastTimer = null;

  // Player state
  let playing = false;
  let playList = [];
  let playIndex = 0;
  let playIsGlobal = false;
  let currentChannel = null;
  let previousChannel = null;
  let backupQueue = [];
  let backupsPromise = null;
  let playFailed = false;
  let hasFirstFrame = false;
  let isBuffering = false;
  let userPaused = false;
  let silentReconnectCount = 0;
  let reconnectTimer = null;
  let healthyPlaySince = 0;
  let hls = null;
  let isDirectVideo = false;
  let bannerTimer = null;
  let numberBuffer = '';
  let numberTimer = null;
  let controlsTimer = null;
  let prewarmDelayTimer = null;
  let prewarmTimer = null;
  let hoverPrewarmTimer = null;
  let lastHoverPrewarmUrl = '';
  let lastHoverPrewarmAt = 0;
  let waitingTimer = null;
  let stallWatchdogTimer = null;
  let netRetryTimer = null;
  let lastVideoTime = -1;
  let stalledSeconds = 0;
  let lastHlsActivityAt = 0;
  let zapDebounceTimer = null;
  let lastZapAt = 0;
  let playToken = 0;

  // Power-user features state (Recent, Boost, Sleep Timer, Recording, Aspect, Stats, Quick Drawer, Multi-View)
  let recentChannels = [];
  let lastWatchedChannel = null;
  let volumePct = 100; // 0..200 (101..200 uses Web Audio GainNode boost)
  let audioCtx = null;
  let gainNode = null;
  let audioSourceAttached = false;
  let aspectMode = 'contain';
  let smoothBufferMode = true; // Persistent: true = ~20s buffer-free RAM mode, false = low-latency LIVE
  let settingsOpen = false;
  let statsVisible = false;
  let statsTimer = null;
  let lastStatsFrames = 0;
  let lastStatsTs = 0;
  let lastLiveCheckTs = 0;
  let sleepRemainingSec = 0;
  let sleepInterval = null;
  let recordingActive = false;
  let recordingPollTimer = null;

  let drawerOpen = false;
  let drawerTab = 'current';
  let drawerTargetSlot = null; // null => Fullscreen Player, 0..3 => Multi-View slot index
  let drawerFavCache = [];

  let mvActive = false;
  let mvCount = 2;
  let mvAudioSlot = 0;
  let mvControlsTimer = null;
  const mvSlots = [null, null, null, null]; // { channel, videoEl, hls, slotEl }

  // ---------- Recent & Continue Watching Persistence ----------
  function loadHistoryState() {
    try {
      const rawR = localStorage.getItem(STORAGE_RECENT);
      recentChannels = rawR ? JSON.parse(rawR) : [];
      if (!Array.isArray(recentChannels)) recentChannels = [];
    } catch (_) { recentChannels = []; }
    try {
      const rawL = localStorage.getItem(STORAGE_LAST);
      lastWatchedChannel = rawL ? JSON.parse(rawL) : null;
    } catch (_) { lastWatchedChannel = null; }
    try {
      const rawM = localStorage.getItem(STORAGE_SMOOTH_MODE);
      smoothBufferMode = rawM === null ? true : rawM === 'true';
    } catch (_) { smoothBufferMode = true; }
    syncBufferModeUI();
    updateResumePill();
  }

  function buildHlsConfig(isMultiView = false) {
    const timing = smoothBufferMode
      ? {
          liveSyncDuration: 20,
          liveMaxLatencyDuration: 36,
          maxLiveSyncPlaybackRate: 1.02,
          maxBufferLength: isMultiView ? 26 : 34,
          maxMaxBufferLength: isMultiView ? 42 : 60,
          backBufferLength: isMultiView ? 10 : 90,
        }
      : {
          liveSyncDurationCount: 2,
          liveMaxLatencyDurationCount: 8,
          maxLiveSyncPlaybackRate: 1.05,
          maxBufferLength: 14,
          maxMaxBufferLength: 26,
          backBufferLength: isMultiView ? 6 : 60,
        };
    return Object.assign(
      {
        enableWorker: true,
        lowLatencyMode: false,
        startLevel: -1,
        testBandwidth: false,
        capLevelToPlayerSize: isMultiView,
        startFragPrefetch: true,
        maxBufferHole: 0.6,
        highBufferWatchdogPeriod: 2,
        nudgeOffset: 0.2,
        nudgeMaxRetry: 8,
        abrEwmaDefaultEstimate: isMultiView ? 1_400_000 : 2_500_000,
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

  // Dynamically clamp Smooth-mode latency inside the stream's actual sliding DVR window
  // (fires on LEVEL_UPDATED, right before hls.js picks the starting live segment),
  // keeping >=2 segment durations (min 6s) away from the eviction back edge so short-window
  // streams like Pluto TV (25s) and MAX Anime (14s) never start on an expiring segment.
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

  function syncBufferModeUI() {
    lastLiveEdgeText = '';
    btnLiveEdge.setAttribute('aria-pressed', String(smoothBufferMode));
    const tip = smoothBufferMode
      ? 'স্মুথ মোড (~২০s বাফার-ফ্রি) · লাইভে যেতে ক্লিক করুন (D)'
      : 'লাইভ মোড (রিয়েল-টাইম) · স্মুথ বাফারে যেতে ক্লিক করুন (D)';
    btnLiveEdge.title = tip;
    btnLiveEdge.setAttribute('aria-label', tip);
    setLiveEdgeUI(0);
    if (bufferModeChips) {
      for (const btn of bufferModeChips.querySelectorAll('.ps-chip')) {
        const active = (btn.dataset.buffer === 'smooth') === smoothBufferMode;
        btn.classList.toggle('active', active);
        btn.setAttribute('aria-pressed', String(active));
      }
    }
  }

  function setSmoothBufferMode(enabled, opts = {}) {
    const next = !!enabled;
    const changed = next !== smoothBufferMode;
    smoothBufferMode = next;
    try {
      localStorage.setItem(STORAGE_SMOOTH_MODE, String(smoothBufferMode));
    } catch (_) {}
    syncBufferModeUI();
    if (opts.notify !== false) {
      showToast(
        smoothBufferMode
          ? 'স্মুথ মোড চালু (~২০s বাফার-ফ্রি)'
          : 'লাইভ মোড চালু (রিয়েল-টাইম)'
      );
    }
    if (changed && opts.reload !== false && playing && currentChannel) {
      startChannelStream(currentChannel, ++playToken, { isReconnect: true, fresh: false });
    }
  }

  function toggleSmoothBufferMode() {
    setSmoothBufferMode(!smoothBufferMode, { notify: true, reload: true });
  }

  function recordWatchedChannel(ch, isGlob) {
    if (!ch || !ch.url) return;
    const entry = {
      name: ch.name || ch.title,
      title: ch.title,
      url: ch.url,
      group: ch.group || '',
      logo: ch.logo || null,
      country: ch.country || '',
      key: ch.key || '',
      topic: ch.topic || '',
      bangla: !!ch.bangla,
      favorite: !!ch.favorite,
      global: !!isGlob,
    };
    recentChannels = [entry, ...recentChannels.filter((x) => x.url !== entry.url)].slice(0, 30);
    lastWatchedChannel = entry;
    try {
      localStorage.setItem(STORAGE_RECENT, JSON.stringify(recentChannels));
      localStorage.setItem(STORAGE_LAST, JSON.stringify(lastWatchedChannel));
    } catch (_) {}
    updateResumePill();
    updateRecentSidebarCount();
  }

  function updateResumePill() {
    if (!lastWatchedChannel || !lastWatchedChannel.url) {
      resumeBtn.classList.add('hidden');
      return;
    }
    resumeLabel.textContent = parseChannelDisplay(lastWatchedChannel.title).clean;
    resumeBtn.classList.remove('hidden');
  }

  function updateRecentSidebarCount() {
    const btn = categoryBar.querySelector(`.cat-btn[data-category="${GUIDE_RECENT}"]`);
    if (!btn || !btn._countEl) return;
    if (recentChannels.length > 0) {
      btn._countEl.textContent = bnDigits(recentChannels.length);
      btn._countEl.classList.remove('hidden');
    } else {
      btn._countEl.classList.add('hidden');
    }
  }

  // ---------- Helpers ----------
  function bnDigits(n) {
    return String(n).replace(/[0-9]/g, (d) => String.fromCharCode(0x09E6 + Number(d)));
  }

  function showToast(msg) {
    toastEl.textContent = msg;
    toastEl.classList.remove('hidden');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => toastEl.classList.add('hidden'), 2200);
  }

  function logoProxyUrl(url) {
    if (!url || !proxyPort) return null;
    return `http://127.0.0.1:${proxyPort}/logo?url=${encodeURIComponent(url)}`;
  }

  function streamProxyUrl(url, opts = null) {
    if (!url || !proxyPort) return url;
    let out = `http://127.0.0.1:${proxyPort}/stream?url=${encodeURIComponent(url)}`;
    if (opts && opts.mode) out += `&mode=${encodeURIComponent(opts.mode)}`;
    if (opts && opts.fresh) out += '&fresh=1';
    return out;
  }

  function isLikelyDirectNonHls(url) {
    if (!url) return false;
    return /\.(mp4|webm|mkv|mp3|aac|ogg|flv|ts|mpd)(\?|$)/i.test(url) || /\/udp\//i.test(url);
  }

  // Fallback for light-dismiss when <dialog closedby="any"> is not natively supported (e.g. WebKitGTK).
  function installDialogLightDismissFallback() {
    if ('closedBy' in HTMLDialogElement.prototype) return;
    const isOutside = (e, dlg) => {
      const r = dlg.getBoundingClientRect();
      return e.clientX < r.left || e.clientX > r.right || e.clientY < r.top || e.clientY > r.bottom;
    };
    for (const dlg of document.querySelectorAll('dialog[closedby="any"]')) {
      let pressedOutside = false;
      dlg.addEventListener('pointerdown', (e) => {
        pressedOutside = isOutside(e, dlg);
      });
      dlg.addEventListener('pointerup', (e) => {
        if (pressedOutside && isOutside(e, dlg)) {
          dlg.close();
        }
        pressedOutside = false;
      });
    }
  }

  // ---------- Sidebar & Global Toggle ----------
  function buildSidebar() {
    const baseTabs = globalMode ? globalTabs : localTabs;
    const activeTabs = baseTabs.length >= 2
      ? [baseTabs[0], baseTabs[1], GUIDE_RECENT, ...baseTabs.slice(2)]
      : [...baseTabs, GUIDE_RECENT];
    shellEl.classList.toggle('global-theme', globalMode);
    localModeBtn.classList.toggle('active', !globalMode);
    localModeBtn.setAttribute('aria-pressed', String(!globalMode));
    globeBtn.classList.toggle('active', globalMode);
    globeBtn.setAttribute('aria-pressed', String(globalMode));

    categoryBar.innerHTML = '';
    for (let i = 0; i < activeTabs.length; i++) {
      const category = activeTabs[i];
      if (i === 3) {
        const div = document.createElement('div');
        div.className = 'sidebar-divider';
        div.setAttribute('role', 'separator');
        categoryBar.appendChild(div);
      }

      const btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'cat-btn' + (category === currentTab ? ' selected' : '');
      btn.dataset.category = category;
      btn.title = category;

      const left = document.createElement('span');
      left.className = 'cat-left';
      const iconSpan = document.createElement('span');
      iconSpan.className = 'cat-icon';
      iconSpan.innerHTML = categoryIconSvg(category);
      const labelSpan = document.createElement('span');
      labelSpan.className = 'cat-label';
      labelSpan.textContent = category;
      left.append(iconSpan, labelSpan);

      btn.appendChild(left);

      if (globalMode || category === GUIDE_RECENT) {
        const countSpan = document.createElement('span');
        countSpan.className = 'cat-count hidden';
        btn.appendChild(countSpan);
        btn._countEl = countSpan;
      }

      btn.addEventListener('click', () => selectTab(category, false));
      categoryBar.appendChild(btn);
    }
    updateRecentSidebarCount();
    categoryBar.scrollTop = 0;
  }

  function updateCountryTrigger() {
    if (globalCountry) {
      const found = availableCountries.find((c) => c.code === globalCountry);
      countryTriggerLabel.textContent = found
        ? `${found.label} (${bnDigits(found.count)})`
        : globalCountry;
      countryTrigger.classList.add('has-country');
    } else {
      countryTriggerLabel.textContent = globalRegion
        ? 'এই অঞ্চলের সব দেশ'
        : `সব দেশ (${bnDigits(availableCountries.length)}টি)`;
      countryTrigger.classList.remove('has-country');
    }
  }

  function renderCountryOptions(filterText = '') {
    const q = filterText.trim().toLowerCase();
    countryListEl.innerHTML = '';

    if (!q) {
      const allBtn = document.createElement('button');
      allBtn.type = 'button';
      allBtn.className = 'country-opt' + (!globalCountry ? ' selected' : '');
      allBtn.setAttribute('role', 'option');
      allBtn.setAttribute('aria-selected', String(!globalCountry));
      allBtn.innerHTML =
        `<span class="country-opt-code">সব</span>` +
        `<span class="country-opt-name">${globalRegion ? 'এই অঞ্চলের সব দেশ' : 'সব দেশ'}</span>` +
        `<span class="country-opt-count">${bnDigits(availableCountries.length)}</span>` +
        (!globalCountry ? `<span class="country-opt-check" aria-hidden="true">✓</span>` : '');
      allBtn.addEventListener('click', async () => {
        globalCountry = '';
        closeCountryPopover();
        updateCountryTrigger();
        await refreshVisible(true);
      });
      countryListEl.appendChild(allBtn);
    }

    for (const c of availableCountries) {
      if (q && !c.label.toLowerCase().includes(q) && !c.code.toLowerCase().includes(q)) {
        continue;
      }
      const isSel = globalCountry === c.code;
      const opt = document.createElement('button');
      opt.type = 'button';
      opt.className = 'country-opt' + (isSel ? ' selected' : '');
      opt.setAttribute('role', 'option');
      opt.setAttribute('aria-selected', String(isSel));
      opt.innerHTML =
        `<span class="country-opt-code">${c.code}</span>` +
        `<span class="country-opt-name">${c.label}</span>` +
        `<span class="country-opt-count">${bnDigits(c.count)}</span>` +
        (isSel ? `<span class="country-opt-check" aria-hidden="true">✓</span>` : '');
      opt.addEventListener('click', async () => {
        globalCountry = c.code;
        closeCountryPopover();
        updateCountryTrigger();
        await refreshVisible(true);
      });
      countryListEl.appendChild(opt);
    }
  }

  function openCountryPopover() {
    countryPopoverOpen = true;
    countryPopover.classList.remove('hidden');
    countryTrigger.setAttribute('aria-expanded', 'true');
    countrySearchInput.value = '';
    renderCountryOptions('');
    requestAnimationFrame(() => countrySearchInput.focus());
  }

  function closeCountryPopover() {
    if (!countryPopoverOpen) return;
    countryPopoverOpen = false;
    countryPopover.classList.add('hidden');
    countryTrigger.setAttribute('aria-expanded', 'false');
  }

  countryTrigger.addEventListener('click', (e) => {
    e.stopPropagation();
    if (countryPopoverOpen) closeCountryPopover();
    else openCountryPopover();
  });

  countrySearchInput.addEventListener('input', () => {
    renderCountryOptions(countrySearchInput.value);
  });

  countrySearchInput.addEventListener('keydown', (e) => {
    if (e.key === 'Escape') {
      e.preventDefault();
      e.stopPropagation();
      closeCountryPopover();
      countryTrigger.focus();
    } else if (e.key === 'Enter') {
      const first = countryListEl.querySelector('.country-opt');
      if (first) {
        e.preventDefault();
        first.click();
      }
    }
  });

  document.addEventListener('pointerdown', (e) => {
    if (countryPopoverOpen && !countryPickerWrap.contains(e.target)) {
      closeCountryPopover();
    }
  });

  function renderGlobalFacets(facets) {
    globalFilterBar.classList.toggle('hidden', !globalMode);
    if (!globalMode || !facets) return;

    // 1. Update live per-category counts on Global sidebar
    const counts = facets.category_counts || {};
    for (const btn of categoryBar.querySelectorAll('.cat-btn')) {
      const countEl = btn._countEl;
      if (!countEl || btn.dataset.category === GUIDE_RECENT) continue;
      const n = counts[btn.dataset.category] || 0;
      countEl.textContent = bnDigits(n);
      countEl.classList.remove('hidden');
    }
    updateRecentSidebarCount();

    // 2. Render Region quick-filter pills
    const regions = facets.regions || [];
    regionPillsEl.innerHTML = '';
    for (const reg of regions) {
      const pill = document.createElement('button');
      pill.type = 'button';
      const isActive = !globalCountry && globalRegion === reg.id;
      pill.className = 'region-pill' + (isActive ? ' active' : '');
      pill.innerHTML = `<span>${reg.label}</span><span class="region-pill-count">${bnDigits(reg.count)}</span>`;
      pill.addEventListener('click', async () => {
        globalRegion = reg.id;
        globalCountry = '';
        closeCountryPopover();
        await refreshVisible(true);
      });
      regionPillsEl.appendChild(pill);
    }

    // 3. Update custom dark glass Country picker when list changes
    const countries = facets.countries || [];
    const sig = globalRegion + '|' + countries.map((c) => c.code + ':' + c.count).join(',');
    if (sig !== lastCountriesSig) {
      lastCountriesSig = sig;
      availableCountries = countries;
      if (countryPopoverOpen) {
        renderCountryOptions(countrySearchInput.value);
      }
    }
    updateCountryTrigger();
  }

  function updateSidebarSelection() {
    const activeTab = query ? GUIDE_ALL : currentTab;
    for (const btn of categoryBar.querySelectorAll('.cat-btn')) {
      btn.classList.toggle('selected', btn.dataset.category === activeTab);
    }
  }

  async function selectTab(category, unverified) {
    currentTab = category;
    recovery = unverified;
    if (searchInput.value.length > 0) {
      searchInput.value = '';
      query = '';
      clearSearchBtn.classList.add('hidden');
      searchKbd.classList.remove('hidden');
    }
    updateSidebarSelection();
    // Prioritize in background without blocking immediate category render
    invoke('prioritize_tab', { tab: currentTab, global: globalMode }).catch(() => {});
    await refreshVisible(true);
  }

  async function setGlobalMode(enable) {
    if (Boolean(enable) === globalMode) return;
    await toggleGlobalMode();
  }

  async function toggleGlobalMode() {
    closeCountryPopover();
    if (!globalMode) {
      // Save current local state before entering Global Mode
      savedLocalState = {
        tab: currentTab,
        query,
        recovery,
        scrollTop: gridEl.scrollTop,
      };
      globalMode = true;
      currentTab = GUIDE_ALL;
      query = '';
      recovery = false;
      searchInput.value = '';
      searchInput.placeholder = 'চ্যানেল বা দেশ খুঁজুন';
      clearSearchBtn.classList.add('hidden');
      searchKbd.classList.remove('hidden');
      globalFilterBar.classList.remove('hidden');
      const st = await invoke('set_global_mode', { enabled: true });
      if (st) repoStatus = st;
      buildSidebar();
      updateSidebarSelection();
      await refreshVisible(true);
      showToast('বিশ্ব চ্যানেল চালু হয়েছে (iptv-org)');
    } else {
      // Return to exact previous local state
      globalMode = false;
      currentTab = savedLocalState.tab;
      query = savedLocalState.query;
      recovery = savedLocalState.recovery;
      searchInput.value = query;
      searchInput.placeholder = 'চ্যানেল খুঁজুন';
      clearSearchBtn.classList.toggle('hidden', query.length === 0);
      searchKbd.classList.toggle('hidden', query.length > 0);
      globalFilterBar.classList.add('hidden');
      const st = await invoke('set_global_mode', { enabled: false });
      if (st) repoStatus = st;
      buildSidebar();
      updateSidebarSelection();
      await refreshVisible(false);
      gridEl.scrollTop = savedLocalState.scrollTop;
      showToast('নিজস্ব চ্যানেল তালিকায় ফিরে এসেছেন');
    }
  }

  localModeBtn.addEventListener('click', () => setGlobalMode(false));
  globeBtn.addEventListener('click', () => setGlobalMode(true));

  // ---------- Incremental Grid Rendering (Preserves Scroll, Focus & Logos) ----------
  async function refreshVisible(resetScroll = false) {
    const seq = ++visibleReqSeq;
    const reqGlobal = globalMode;

    if (!query && currentTab === GUIDE_RECENT && !recovery) {
      rows = recentChannels.slice();
      if (resetScroll) renderedLimit = RENDER_CHUNK;
      renderGrid(resetScroll);
      renderHeaderAndEmpty();
      return;
    }

    const scope = query ? GUIDE_ALL : currentTab;
    const res = await invoke('get_visible', {
      tab: scope,
      query,
      recovery,
      global: reqGlobal,
      region: reqGlobal ? globalRegion : '',
      country: reqGlobal ? globalCountry : '',
    });
    // Drop stale responses if user switched category, search, or Global mode in-flight
    if (seq !== visibleReqSeq || reqGlobal !== globalMode) return;
    rows = res.channels || [];
    repoStatus = res.status || repoStatus;
    if (resetScroll) {
      renderedLimit = RENDER_CHUNK;
    }
    if (reqGlobal && res.facets) {
      renderGlobalFacets(res.facets);
    }
    renderGrid(resetScroll);
    renderHeaderAndEmpty();
  }

  async function refreshStatusOnly() {
    if (playing || mvActive) return;
    const reqGlobal = globalMode;
    try {
      const st = await invoke('get_status', { global: reqGlobal });
      if (reqGlobal !== globalMode || !st) return;
      const verifiedChanged = st.verified_count !== repoStatus.verified_count;
      const catalogChanged = st.total_catalog !== repoStatus.total_catalog;
      repoStatus = st;
      renderHeaderAndEmpty();
      if (verifiedChanged || catalogChanged || (rows.length === 0 && st.verified_count > 0)) {
        await refreshVisible(false);
      }
    } catch (_) {}
  }

  function scheduleRefresh() {
    if (renderPending || playing) return;
    renderPending = true;
    requestAnimationFrame(async () => {
      renderPending = false;
      await refreshVisible(false);
    });
  }

  function createTileNode(ch) {
    const tile = document.createElement('div');
    tile.className = 'tile';
    tile.tabIndex = 0;
    tile.setAttribute('role', 'listitem');
    tile.dataset.url = ch.url;

    const meta = document.createElement('div');
    meta.className = 'tile-meta';

    const metaLeft = document.createElement('div');
    metaLeft.className = 'tile-meta-left';

    const num = document.createElement('span');
    num.className = 'tile-num';

    const ccBadge = document.createElement('span');
    ccBadge.className = 'tile-cc hidden';

    const qualBadge = document.createElement('span');
    qualBadge.className = 'tile-qual hidden';

    metaLeft.append(num, ccBadge, qualBadge);

    const star = document.createElement('button');
    star.type = 'button';
    star.className = 'tile-star';
    star.tabIndex = -1;
    star.setAttribute('aria-label', 'পছন্দের তালিকা');
    star.innerHTML = STAR_SVG;
    star.addEventListener('click', (e) => {
      e.stopPropagation();
      toggleFavoriteForUrl(tile.dataset.url);
    });

    meta.append(metaLeft, star);

    const stage = document.createElement('div');
    stage.className = 'tile-stage';

    const logoPad = document.createElement('div');
    logoPad.className = 'tile-logo-pad';

    const fallback = document.createElement('span');
    fallback.className = 'tile-fallback';

    const logo = document.createElement('img');
    logo.className = 'tile-logo';
    logo.alt = '';
    logo.decoding = 'async';
    logo.addEventListener('load', () => {
      if (!logo.getAttribute('src')) return;
      fallback.classList.add('hidden');
      logo.classList.add('loaded');
    });
    logo.addEventListener('error', () => {
      logo.classList.remove('loaded');
      fallback.classList.remove('hidden');
    });

    const playBadge = document.createElement('span');
    playBadge.className = 'tile-play-badge';
    playBadge.setAttribute('aria-hidden', 'true');
    playBadge.innerHTML = PLAY_SVG;

    logoPad.append(fallback, logo);
    stage.append(meta, logoPad, playBadge);

    const name = document.createElement('div');
    name.className = 'tile-name';

    tile.append(stage, name);

    tile.addEventListener('click', () => {
      clearTimeout(hoverPrewarmTimer);
      hoverPrewarmTimer = null;
      const idx = rows.findIndex((r) => r.url === tile.dataset.url);
      if (idx >= 0) openPlayer(idx);
    });

    const scheduleHoverPrewarm = () => {
      if (playing || mvActive) return;
      const url = tile.dataset.url;
      if (!url || !/^https?:\/\//i.test(url) || isLikelyDirectNonHls(url)) return;
      clearTimeout(hoverPrewarmTimer);
      hoverPrewarmTimer = setTimeout(() => {
        hoverPrewarmTimer = null;
        if (playing || mvActive) return;
        const now = Date.now();
        if (url === lastHoverPrewarmUrl && now - lastHoverPrewarmAt < 8000) return;
        lastHoverPrewarmUrl = url;
        lastHoverPrewarmAt = now;
        invoke('prewarm_channels', { urls: [url] }).catch(() => {});
      }, 160);
    };
    const cancelHoverPrewarm = () => {
      clearTimeout(hoverPrewarmTimer);
      hoverPrewarmTimer = null;
    };
    tile.addEventListener('pointerenter', scheduleHoverPrewarm);
    tile.addEventListener('pointerleave', cancelHoverPrewarm);
    tile.addEventListener('focus', scheduleHoverPrewarm);
    tile.addEventListener('blur', cancelHoverPrewarm);

    tile.addEventListener('contextmenu', (e) => {
      e.preventDefault();
      toggleFavoriteForUrl(tile.dataset.url);
    });

    tile.addEventListener('keydown', (e) => {
      if (e.key === 'Enter' || e.key === ' ') {
        e.preventDefault();
        const idx = rows.findIndex((r) => r.url === tile.dataset.url);
        if (idx >= 0) openPlayer(idx);
      } else if (e.key === 'f' || e.key === 'F') {
        e.preventDefault();
        toggleFavoriteForUrl(tile.dataset.url);
      }
    });

    tile._refs = { num, ccBadge, qualBadge, fallback, logo, star, name, logoUrl: null };
    return tile;
  }

  function updateTileNode(tile, ch, index) {
    const refs = tile._refs;
    const digits = bnDigits(index + 1);
    const parsed = parseChannelDisplay(ch.title);

    if (refs.num.textContent !== digits) refs.num.textContent = digits;
    if (refs.name.textContent !== parsed.clean) refs.name.textContent = parsed.clean;
    if (tile.title !== ch.title) tile.title = ch.title;

    const fbText = parsed.clean
      .split(/\s+/)
      .filter(Boolean)
      .slice(0, 2)
      .map((w) => Array.from(w)[0] || '')
      .join('')
      .toUpperCase() || digits;
    if (refs.fallback.textContent !== fbText) refs.fallback.textContent = fbText;

    if (globalMode && ch.country) {
      if (refs.ccBadge.textContent !== ch.country) refs.ccBadge.textContent = ch.country;
      refs.ccBadge.classList.remove('hidden');
    } else {
      refs.ccBadge.classList.add('hidden');
    }

    if (parsed.quality) {
      if (refs.qualBadge.textContent !== parsed.quality) refs.qualBadge.textContent = parsed.quality;
      refs.qualBadge.classList.toggle('hd', parsed.isHd);
      refs.qualBadge.classList.remove('hidden');
    } else {
      refs.qualBadge.classList.add('hidden');
    }

    refs.star.classList.toggle('fav', !!ch.favorite);
    tile.classList.toggle('below-fold', index >= 24);

    const wantedLogo = ch.logo || null;
    if (refs.logoUrl !== wantedLogo) {
      refs.logoUrl = wantedLogo;
      if (wantedLogo) {
        refs.logo.classList.remove('loaded');
        refs.fallback.classList.remove('hidden');
        refs.logo.src = logoProxyUrl(wantedLogo);
      } else {
        refs.logo.removeAttribute('src');
        refs.logo.classList.remove('loaded');
        refs.fallback.classList.remove('hidden');
      }
    }
  }

  function renderGrid(resetScroll) {
    const activeEl = document.activeElement;
    const gridHadFocus = activeEl && gridEl.contains(activeEl);
    const focusedUrl = gridHadFocus && activeEl.dataset ? activeEl.dataset.url : null;
    const focusedOldIndex = focusedUrl
      ? Array.from(gridEl.children).indexOf(activeEl)
      : -1;
    const prevScrollTop = gridEl.scrollTop;

    const displayCount = Math.min(rows.length, renderedLimit);
    const nextUrls = new Set();
    for (let i = 0; i < displayCount; i++) {
      const ch = rows[i];
      nextUrls.add(ch.url);
      let node = tileNodes.get(ch.url);
      if (!node) {
        node = createTileNode(ch);
        tileNodes.set(ch.url, node);
      }
      updateTileNode(node, ch, i);
    }

    for (const [url, node] of tileNodes.entries()) {
      if (!nextUrls.has(url)) {
        if (node.parentNode === gridEl) gridEl.removeChild(node);
        tileNodes.delete(url);
      }
    }

    for (let i = 0; i < displayCount; i++) {
      const desired = tileNodes.get(rows[i].url);
      const currentAtPos = gridEl.children[i];
      if (currentAtPos !== desired) {
        gridEl.insertBefore(desired, currentAtPos || null);
      }
    }

    if (resetScroll) {
      gridEl.scrollTop = 0;
    } else {
      gridEl.scrollTop = prevScrollTop;
    }

    if (gridHadFocus && displayCount > 0 && focusedUrl) {
      const target = tileNodes.get(focusedUrl)
        || gridEl.children[Math.max(0, Math.min(focusedOldIndex, displayCount - 1))];
      if (target && document.activeElement !== target) {
        target.focus({ preventScroll: true });
      }
    }
  }

  // Progressively load more tiles as the user scrolls huge Global channel lists
  gridEl.addEventListener('scroll', () => {
    if (renderedLimit >= rows.length) return;
    if (gridEl.scrollTop + gridEl.clientHeight >= gridEl.scrollHeight - 400) {
      renderedLimit = Math.min(rows.length, renderedLimit + RENDER_CHUNK);
      renderGrid(false);
    }
  });

  function renderHeaderAndEmpty() {
    const baseLabel = recovery ? 'যাচাই হয়নি' : query ? 'খোঁজের ফল' : currentTab;
    summaryEl.textContent = baseLabel;
    summaryCountEl.textContent = `${bnDigits(rows.length)}টি`;

    if (repoStatus.offline) {
      summaryLiveText.textContent = 'ইন্টারনেট নেই';
      summaryLiveChip.classList.add('offline');
      summaryLiveChip.classList.remove('hidden');
    } else if (repoStatus.scanning) {
      summaryLiveText.textContent = 'যাচাই চলছে';
      summaryLiveChip.classList.remove('offline');
      summaryLiveChip.classList.remove('hidden');
    } else {
      summaryLiveChip.classList.add('hidden');
    }

    // Show separate checking log bars for Local vs Global mode
    localLogBar.classList.toggle('hidden', globalMode);
    globalLogBar.classList.toggle('hidden', !globalMode);
    const activeLogBar = globalMode ? globalLogBar : localLogBar;
    const activeLogText = globalMode ? globalLogText : localLogText;
    activeLogBar.classList.toggle('scanning', !!repoStatus.scanning);
    activeLogBar.classList.toggle('offline', !!repoStatus.offline);
    if (repoStatus.log_line) {
      activeLogText.textContent = repoStatus.log_line;
    }

    const isEmpty = rows.length === 0;
    gridEl.classList.toggle('hidden', isEmpty);
    statusEl.classList.toggle('hidden', !isEmpty);
    if (!isEmpty) return;

    if (query) {
      statusEl.textContent = 'এই নামে কোনো চ্যানেল পাওয়া যায়নি।';
    } else if (currentTab === GUIDE_RECENT) {
      statusEl.textContent = 'এখনও কোনো চ্যানেল দেখেননি।\nযে চ্যানেল দেখবেন তা এখানে স্বয়ংক্রিয়ভাবে জমা হবে।';
    } else if (currentTab === GUIDE_FAV && repoStatus.favorites_empty) {
      statusEl.textContent = 'পছন্দের চ্যানেল রাখতে তারায় চাপুন\nঅথবা চ্যানেলে রাইট-ক্লিক করুন।';
    } else if (recovery) {
      statusEl.textContent = 'যাচাই বাকি নেই। ফিরে যেতে Esc চাপুন।';
    } else if (repoStatus.offline) {
      statusEl.textContent = 'ইন্টারনেট নেই। সংযোগ ফিরলে আবার খোঁজা হবে।';
    } else if (repoStatus.scanning) {
      statusEl.textContent =
        `${globalMode ? 'বিশ্ব চ্যানেল' : 'চ্যানেল'} খোঁজা হচ্ছে…\n${bnDigits(repoStatus.progress)}টি যাচাই হয়েছে।\nযাচাই বাকি আছে এমন লিংক দেখতে ‘আরও’ চাপুন।`;
    } else {
      statusEl.textContent = 'এখানে এখন কোনো চ্যানেল পাওয়া যায়নি।\nইন্টারনেট দেখে ‘আরও’ থেকে আবার চেষ্টা করুন।';
    }
  }

  async function toggleFavoriteForUrl(url) {
    if (!url) return;
    const added = await invoke('toggle_favorite', { url, global: globalMode });
    showToast(added ? 'পছন্দে যোগ হয়েছে' : 'পছন্দ থেকে সরানো হয়েছে');
    await refreshVisible(false);
  }

  // ---------- Search ----------
  searchInput.addEventListener('input', async () => {
    const val = searchInput.value;
    clearSearchBtn.classList.toggle('hidden', val.length === 0);
    searchKbd.classList.toggle('hidden', val.length > 0);
    query = val.trim();
    updateSidebarSelection();
    await refreshVisible(true);
  });

  clearSearchBtn.addEventListener('click', async () => {
    searchInput.value = '';
    query = '';
    clearSearchBtn.classList.add('hidden');
    searchKbd.classList.remove('hidden');
    updateSidebarSelection();
    await refreshVisible(true);
    searchInput.focus();
  });

  searchInput.addEventListener('keydown', (e) => {
    if (e.key === 'Enter' && rows.length > 0) {
      e.preventDefault();
      const first = gridEl.children[0];
      if (first) first.focus();
    }
  });

  // ---------- Options & Custom Sources Dialogs ----------
  moreBtn.addEventListener('click', () => {
    optionsDialog.showModal();
  });

  optionsDialog.addEventListener('click', async (e) => {
    const btn = e.target.closest('.option-item');
    if (!btn) return;
    const action = btn.dataset.action;
    optionsDialog.close();
    if (action === 'reload') {
      await invoke('manual_refresh', { global: globalMode });
      showToast('আবার যাচাই শুরু হয়েছে');
      await refreshVisible(false);
    } else if (action === 'recovery') {
      await selectTab(GUIDE_ALL, true);
    } else if (action === 'sources') {
      await openCustomSourcesDialog();
    } else if (action === 'multiview') {
      openMultiView(2);
    } else if (action === 'shortcuts') {
      shortcutsDialog.showModal();
    }
  });

  resumeBtn.addEventListener('click', () => {
    if (!lastWatchedChannel) return;
    const idx = rows.findIndex((r) => r.url === lastWatchedChannel.url);
    if (idx >= 0) {
      openPlayer(idx, rows, globalMode);
    } else {
      const list = recentChannels.length > 0 ? recentChannels : [lastWatchedChannel];
      const rIdx = Math.max(0, list.findIndex((r) => r.url === lastWatchedChannel.url));
      openPlayer(rIdx, list, !!lastWatchedChannel.global);
    }
  });

  multiViewBtn.addEventListener('click', () => {
    openMultiView(2);
  });

  async function openCustomSourcesDialog() {
    await renderCustomSources();
    sourcesDialog.showModal();
  }

  async function renderCustomSources() {
    const entries = await invoke('get_custom_sources');
    customSourcesList.innerHTML = '';
    emptyCustomText.classList.toggle('hidden', entries.length > 0);
    for (const entry of entries) {
      const row = document.createElement('div');
      row.className = 'custom-source-row';
      const nameSpan = document.createElement('span');
      nameSpan.className = 'custom-source-name';
      nameSpan.textContent = entry.name;
      nameSpan.title = entry.url;

      const delBtn = document.createElement('button');
      delBtn.type = 'button';
      delBtn.className = 'custom-source-del';
      delBtn.textContent = 'মুছুন';
      delBtn.addEventListener('click', async () => {
        await invoke('remove_custom_source', { url: entry.url });
        await renderCustomSources();
        showToast(`মুছে ফেলা হয়েছে ${entry.name}`);
      });

      row.append(nameSpan, delBtn);
      customSourcesList.appendChild(row);
    }
  }

  addSourceBtn.addEventListener('click', async () => {
    const name = sourceNameInput.value.trim();
    const url = sourceUrlInput.value.trim();
    try {
      await invoke('add_custom_source', { name, url });
      sourceNameInput.value = '';
      sourceUrlInput.value = '';
      await renderCustomSources();
      showToast('তালিকা যোগ হয়েছে');
    } catch (err) {
      showToast(String(err));
    }
  });

  closeSourcesBtn.addEventListener('click', () => {
    sourcesDialog.close();
  });

  // ---------- Main Player + Detached PiP Pop-Up Viewer ----------
  function prewarmNeighbors() {
    if (!playing || isBuffering || playList.length < 2) return;
    const n = playList.length;
    const currentUrl = playList[playIndex] ? playList[playIndex].url : null;
    const urls = [];
    for (const off of [1, -1, 2]) {
      const ch = playList[(playIndex + off + n) % n];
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
    // Kick off neighbor pre-warming 250ms after active manifest request starts
    prewarmDelayTimer = setTimeout(() => {
      prewarmNeighbors();
      prewarmTimer = setInterval(prewarmNeighbors, 5000);
    }, 250);
  }

  function hideBufferPill() {
    clearTimeout(waitingTimer);
    waitingTimer = null;
    isBuffering = false;
    playerBufferPill.classList.add('hidden');
  }

  function scheduleBufferPill(labelText = 'অপেক্ষা করুন…', delayMs = 400) {
    if (!playing || playFailed) return;
    isBuffering = true;
    clearTimeout(waitingTimer);
    waitingTimer = setTimeout(() => {
      waitingTimer = null;
      if (playing && !playFailed && isBuffering && !playerVideo.paused) {
        playerBufferPill.textContent = labelText;
        playerBufferPill.classList.remove('hidden');
      }
    }, delayMs);
  }

  function stopStallWatchdog() {
    clearInterval(stallWatchdogTimer);
    stallWatchdogTimer = null;
    stalledSeconds = 0;
    lastVideoTime = -1;
  }

  function startStallWatchdog(token) {
    stopStallWatchdog();
    lastVideoTime = playerVideo.currentTime;
    stalledSeconds = 0;
    lastHlsActivityAt = Date.now();
    stallWatchdogTimer = setInterval(() => {
      if (!playing || playFailed || token !== playToken) {
        stopStallWatchdog();
        return;
      }
      if (userPaused) {
        stalledSeconds = 0;
        lastVideoTime = playerVideo.currentTime;
        return;
      }
      if (playerVideo.ended) {
        stopStallWatchdog();
        if (!reconnectCurrentStream(token, 'ended')) {
          handleStreamUnavailable(token);
        }
        return;
      }
      if (playerVideo.paused && (hasFirstFrame || playerVideo.readyState >= 2)) {
        playerVideo.play().catch(() => {});
      }
      const nowTime = playerVideo.currentTime;
      if (nowTime > lastVideoTime + 0.05) {
        lastVideoTime = nowTime;
        stalledSeconds = 0;
        if (!healthyPlaySince) healthyPlaySince = Date.now();
        else if (silentReconnectCount > 0 && Date.now() - healthyPlaySince >= 20000) {
          silentReconnectCount = 0;
        }
        if (isBuffering) hideBufferPill();
        return;
      }
      stalledSeconds += 2;

      const buf = playerVideo.buffered;
      const nudgeForwardGap = () => {
        for (let i = 0; i < buf.length; i++) {
          const start = buf.start(i);
          const end = buf.end(i);
          if (start > nowTime + 0.1 && end - start > 0.4) {
            try {
              playerVideo.currentTime = start + 0.1;
              return true;
            } catch (_) {}
            break;
          }
        }
        return false;
      };

      if (!hasFirstFrame) {
        // Initial startup: never abort an in-flight first segment download at 6s!
        // Match Android Phone's 18s startup grace (up to 24s while fragments are actively arriving).
        if (stalledSeconds >= 6 && buf.length > 0) {
          nudgeForwardGap();
          playerVideo.play().catch(() => {});
        }
        const recentlyActive = Date.now() - lastHlsActivityAt < 8000;
        const startupLimit = recentlyActive ? 24 : 18;
        if (stalledSeconds >= startupLimit) {
          stopStallWatchdog();
          if (!reconnectCurrentStream(token, 'startup_stall')) {
            handleStreamUnavailable(token);
          }
        }
        return;
      }

      // Active playback recovery:
      // 6s -> nudge across buffered PTS gap only; 10s -> kick hls.startLoad(); 16s -> fresh reconnect.
      if (stalledSeconds === 6) {
        nudgeForwardGap();
        playerVideo.play().catch(() => {});
      } else if (stalledSeconds === 10) {
        if (!nudgeForwardGap() && hls) {
          try { hls.startLoad(); } catch (_) {}
        }
        playerVideo.play().catch(() => {});
      } else if (stalledSeconds >= 16) {
        stopStallWatchdog();
        if (!reconnectCurrentStream(token, 'stall')) {
          handleStreamUnavailable(token);
        }
      }
    }, 2000);
  }

  function syncVideoActiveBodyClass() {
    document.body.classList.toggle('video-active', playing || mvActive);
  }

  function openPlayer(index, customList = null, isGlobal = globalMode) {
    if (mvActive) closeMultiView(false);
    const sourceList = customList || rows;
    if (!sourceList || sourceList.length === 0) return;
    playList = sourceList.slice();
    playIndex = Math.max(0, Math.min(index, playList.length - 1));
    playIsGlobal = isGlobal;
    lastZapAt = 0;
    playing = true;
    syncVideoActiveBodyClass();
    invoke('set_playback_active', { active: true });
    playerOverlay.classList.remove('hidden');
    showControlsTemporarily();
    playCurrent();
  }

  async function closePlayer(resumeScanning = true) {
    if (!playing) return;
    playing = false;
    syncVideoActiveBodyClass();
    playToken++;
    clearTimeout(bannerTimer);
    clearTimeout(numberTimer);
    clearTimeout(controlsTimer);
    clearTimeout(zapDebounceTimer);
    clearTimeout(netRetryTimer);
    clearTimeout(reconnectTimer);
    reconnectTimer = null;
    userPaused = false;
    silentReconnectCount = 0;
    healthyPlaySince = 0;
    stopPrewarmLoop();
    stopStallWatchdog();
    hideBufferPill();
    hidePlayerStatus();
    closeSettingsMenu();
    closeQuickDrawer();
    stopStatsLoop();
    if (recordingActive) await stopRecordingSession(true);
    backupsPromise = null;
    setCursorHidden(false);
    numberBuffer = '';
    numberEntry.classList.add('hidden');
    destroyStream(true);

    try {
      const win = getCurrentWindow();
      if (await win.isFullscreen()) {
        await win.setFullscreen(false);
      }
    } catch (_) {}

    playerOverlay.classList.add('hidden');
    if (resumeScanning) {
      await invoke('set_playback_active', { active: false });
      await refreshVisible(false);
    }
  }

  async function detachToPip() {
    if (!playing || playList.length === 0) return;
    const session = {
      channels: playList,
      index: playIndex,
      global: playIsGlobal,
      volume: Math.min(1, volumePct / 100),
      muted: playerVideo.muted,
      smooth_mode: smoothBufferMode,
    };

    // Stop main player playback smoothly and hand off to detached PiP window
    playing = false;
    syncVideoActiveBodyClass();
    playToken++;
    clearTimeout(bannerTimer);
    clearTimeout(numberTimer);
    clearTimeout(controlsTimer);
    clearTimeout(zapDebounceTimer);
    clearTimeout(netRetryTimer);
    clearTimeout(reconnectTimer);
    reconnectTimer = null;
    userPaused = false;
    silentReconnectCount = 0;
    healthyPlaySince = 0;
    stopPrewarmLoop();
    stopStallWatchdog();
    hideBufferPill();
    hidePlayerStatus();
    closeSettingsMenu();
    closeQuickDrawer();
    stopStatsLoop();
    if (recordingActive) await stopRecordingSession(true);
    backupsPromise = null;
    setCursorHidden(false);
    numberBuffer = '';
    numberEntry.classList.add('hidden');
    destroyStream(true);

    try {
      const win = getCurrentWindow();
      if (await win.isFullscreen()) {
        await win.setFullscreen(false);
      }
    } catch (_) {}

    playerOverlay.classList.add('hidden');
    try {
      await invoke('open_pip', { session });
    } catch (err) {
      showToast('PiP চালু করা যায়নি');
      openPlayer(session.index, session.channels, session.global);
    }
  }

  function destroyStream(hardReset = false) {
    clearTimeout(netRetryTimer);
    netRetryTimer = null;
    clearTimeout(reconnectTimer);
    reconnectTimer = null;
    stopStallWatchdog();
    hideBufferPill();
    if (hls) {
      hls.destroy();
      hls = null;
    }
    if (hardReset || isDirectVideo) {
      playerVideo.pause();
      playerVideo.removeAttribute('src');
      playerVideo.load();
      isDirectVideo = false;
    }
  }

  function syncPlayerFavoriteUI() {
    const isFav = !!(currentChannel && currentChannel.favorite);
    btnPlayerFav.classList.toggle('fav', isFav);
    btnPlayerFav.setAttribute('aria-pressed', String(isFav));
    const label = isFav ? 'পছন্দ থেকে সরান (H)' : 'পছন্দে যোগ করুন (H)';
    btnPlayerFav.title = label;
    btnPlayerFav.setAttribute('aria-label', label);
  }

  async function toggleCurrentPlayerFavorite() {
    if (!playing || !currentChannel || !currentChannel.url) return;
    const url = currentChannel.url;
    const added = await invoke('toggle_favorite', { url, global: playIsGlobal });
    currentChannel.favorite = !!added;
    if (playList[playIndex] && playList[playIndex].url === url) {
      playList[playIndex].favorite = !!added;
    }
    for (const r of rows) {
      if (r.url === url) r.favorite = !!added;
    }
    for (const r of recentChannels) {
      if (r.url === url) r.favorite = !!added;
    }
    const tile = tileNodes.get(url);
    if (tile && tile._refs && tile._refs.star) {
      tile._refs.star.classList.toggle('fav', !!added);
    }
    syncPlayerFavoriteUI();
    showToast(added ? 'পছন্দে যোগ হয়েছে' : 'পছন্দ থেকে সরানো হয়েছে');
  }

  function reconnectCurrentStream(token, reason) {
    if (token !== playToken || !playing || !currentChannel) return false;
    if (healthyPlaySince > 0 && Date.now() - healthyPlaySince >= 20000) {
      silentReconnectCount = 0;
    }
    const maxAttempts = hasFirstFrame ? 4 : 2;
    if (silentReconnectCount >= maxAttempts) {
      return false;
    }
    silentReconnectCount++;
    healthyPlaySince = 0;
    const backoffMs = [300, 1100, 2200, 3500][Math.min(silentReconnectCount - 1, 3)];
    const targetCh = currentChannel;
    const nextToken = ++playToken;
    destroyStream(false);
    scheduleBufferPill('সংযোগ পুনঃস্থাপন হচ্ছে…', 450);
    reconnectTimer = setTimeout(() => {
      reconnectTimer = null;
      if (!playing || nextToken !== playToken || currentChannel !== targetCh) return;
      startChannelStream(targetCh, nextToken, { isReconnect: true, fresh: true, reason });
    }, backoffMs);
    return true;
  }

  function playCurrent() {
    if (!playing || playList.length === 0) return;
    clearTimeout(zapDebounceTimer);
    clearTimeout(reconnectTimer);
    reconnectTimer = null;
    stopPrewarmLoop();
    silentReconnectCount = 0;
    healthyPlaySince = 0;
    const selected = playList[playIndex];
    const token = ++playToken;
    backupQueue = [];

    // Fetch backup stream URLs in parallel — never block playback start on IPC!
    backupsPromise = invoke('get_backups', {
      url: selected.url,
      key: selected.key,
      global: playIsGlobal,
    })
      .then((list) => {
        if (token === playToken) {
          backupQueue = Array.isArray(list) ? list : [];
        }
        return backupQueue;
      })
      .catch(() => []);

    startChannelStream(selected, token);
    schedulePrewarmLoop();
  }

  function startChannelStream(ch, token = ++playToken, opts = {}) {
    const isReconnect = !!opts.isReconnect;
    if (!isReconnect) {
      if (currentChannel && currentChannel.url && ch && ch.url !== currentChannel.url) {
        previousChannel = currentChannel;
      }
      if (recordingActive) {
        stopRecordingSession(false);
      }
      silentReconnectCount = 0;
      healthyPlaySince = 0;
    }
    userPaused = false;
    playFailed = false;
    hasFirstFrame = false;
    currentChannel = ch;
    destroyStream(false);
    hidePlayerStatus();
    if (!isReconnect) {
      qualitySection.classList.add('hidden');
      qualityChips.innerHTML = '';
    }
    setLiveEdgeUI(0);
    playerVideo.playbackRate = 1.0;

    const displayTitle = parseChannelDisplay(ch.title).clean;
    playerNowTitle.textContent = `${bnDigits(playIndex + 1)}.  ${displayTitle}`;
    syncPlayerFavoriteUI();
    if (!isReconnect) {
      showBanner(`${bnDigits(playIndex + 1)}.  ${displayTitle}`);
    }
    // Pre-warmed channels start in <300ms with zero loading pill flash;
    // uncached channels show a clean pill after 350ms.
    scheduleBufferPill(isReconnect ? 'সংযোগ পুনঃস্থাপন হচ্ছে…' : `${displayTitle} চালু হচ্ছে…`, isReconnect ? 500 : 350);

    const proxiedHls = streamProxyUrl(ch.url, { mode: 'hls', fresh: !!opts.fresh });
    const proxiedDirect = streamProxyUrl(ch.url, { fresh: !!opts.fresh });
    const isHlsCandidate = /\.m3u8?(\?|$)/i.test(ch.url) || !isLikelyDirectNonHls(ch.url);

    if (isHlsCandidate && window.Hls && window.Hls.isSupported()) {
      let startedOnce = false;
      let mediaRecoveryCount = 0;
      let lastMediaRecoveryAt = 0;
      let netRecoveryCount = 0;

      // Aligned with Rust pre-warmer (FAST_START_MAX_BPS = 2_500_000) + persistent Smooth (~20s) / Live mode
      hls = new window.Hls(buildHlsConfig(false));

      hls.on(window.Hls.Events.ERROR, (_ev, data) => {
        if (token !== playToken || !playing) return;
        if (!data.fatal) return;

        const httpCode = data.response ? Number(data.response.code) : 0;
        // Fast-handoff: proxy returns 415 immediately when an extensionless URL is raw TS/MP4/DASH
        if (
          data.details === window.Hls.ErrorDetails.MANIFEST_PARSING_ERROR ||
          (data.details === window.Hls.ErrorDetails.MANIFEST_LOAD_ERROR && httpCode === 415)
        ) {
          if (hls) {
            hls.destroy();
            hls = null;
          }
          playDirectVideo(proxiedDirect, token);
          return;
        }

        if (data.type === window.Hls.ErrorTypes.NETWORK_ERROR) {
          // Expired token/session (401/403/404/410) -> re-bootstrap fresh master session immediately!
          if (httpCode === 401 || httpCode === 403 || httpCode === 404 || httpCode === 410) {
            if (!reconnectCurrentStream(token, `http_${httpCode}`)) {
              handleStreamUnavailable(token);
            }
            return;
          }
          if (netRecoveryCount < 1 && hls) {
            netRecoveryCount++;
            clearTimeout(netRetryTimer);
            netRetryTimer = setTimeout(() => {
              if (token === playToken && playing && hls) {
                try { hls.startLoad(); } catch (_) {}
              }
            }, 500);
            return;
          }
          if (!reconnectCurrentStream(token, 'network')) {
            handleStreamUnavailable(token);
          }
          return;
        }

        if (data.type === window.Hls.ErrorTypes.MEDIA_ERROR) {
          const now = Date.now();
          if (now - lastMediaRecoveryAt > 12000) {
            mediaRecoveryCount = 0;
          }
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
          if (!reconnectCurrentStream(token, 'media')) {
            handleStreamUnavailable(token);
          }
          return;
        }

        if (!reconnectCurrentStream(token, 'fatal')) {
          handleStreamUnavailable(token);
        }
      });

      hls.loadSource(proxiedHls);
      hls.attachMedia(playerVideo);
      hls.on(window.Hls.Events.MANIFEST_PARSED, () => {
        if (token !== playToken) return;
        lastHlsActivityAt = Date.now();
        populateQualityPicker();
        playerVideo.play().catch(() => {});
      });
      hls.on(window.Hls.Events.LEVEL_UPDATED, (_ev, data) => {
        if (token !== playToken || !hls) return;
        lastHlsActivityAt = Date.now();
        clampSmoothWindowLatency(hls, data && data.details);
      });
      hls.on(window.Hls.Events.LEVEL_SWITCHED, () => {
        if (token === playToken) refreshQualityActiveChip();
      });
      hls.on(window.Hls.Events.FRAG_LOADED, () => {
        if (token === playToken) lastHlsActivityAt = Date.now();
      });
      hls.on(window.Hls.Events.FRAG_BUFFERED, () => {
        if (token !== playToken || !playing) return;
        lastHlsActivityAt = Date.now();
        netRecoveryCount = 0;
        if (!startedOnce) {
          startedOnce = true;
          if (!userPaused && playerVideo.paused) {
            playerVideo.play().catch(() => {});
          }
        }
      });
      startStallWatchdog(token);
    } else {
      playDirectVideo(proxiedDirect, token);
      startStallWatchdog(token);
    }
  }

  function playDirectVideo(url, token) {
    if (token !== playToken) return;
    isDirectVideo = true;
    playerVideo.src = url;
    playerVideo.play().catch(() => {});
  }

  function markVideoLiveFrame() {
    if (!playing || !currentChannel) return;
    hasFirstFrame = true;
    hideBufferPill();
    hidePlayerStatus();
  }

  playerVideo.addEventListener('loadeddata', markVideoLiveFrame);
  playerVideo.addEventListener('canplay', () => {
    if (!playing || !currentChannel) return;
    if (hasFirstFrame) hideBufferPill();
  });

  // ---------- 200% Volume Boost (Web Audio API GainNode) ----------
  function ensureAudioBoostGraph() {
    if (audioSourceAttached) {
      if (audioCtx && audioCtx.state === 'suspended') {
        audioCtx.resume().catch(() => {});
      }
      return true;
    }
    try {
      const Ctx = window.AudioContext || window.webkitAudioContext;
      if (!Ctx) return false;
      audioCtx = new Ctx();
      const source = audioCtx.createMediaElementSource(playerVideo);
      gainNode = audioCtx.createGain();
      gainNode.gain.value = 1.0;
      source.connect(gainNode);
      gainNode.connect(audioCtx.destination);
      audioSourceAttached = true;
      return true;
    } catch (_) {
      return false;
    }
  }

  function applyVolumePct(pct) {
    volumePct = Math.max(0, Math.min(200, Math.round(pct)));
    if (volumePct === 0) {
      playerVideo.muted = true;
      playerVideo.volume = 0;
      if (gainNode) gainNode.gain.value = 1.0;
    } else if (volumePct <= 100) {
      playerVideo.muted = false;
      playerVideo.volume = volumePct / 100;
      if (gainNode) gainNode.gain.value = 1.0;
    } else {
      playerVideo.muted = false;
      playerVideo.volume = 1.0;
      if (ensureAudioBoostGraph() && gainNode) {
        gainNode.gain.value = volumePct / 100;
      } else {
        volumePct = 100;
      }
    }
    syncVolumeUI();
  }

  function syncVolumeUI() {
    const shown = playerVideo.muted ? 0 : volumePct;
    volumeSlider.value = String(shown);
    volumeSlider.style.setProperty('--attr-min', volumeSlider.min || '0');
    volumeSlider.style.setProperty('--attr-max', volumeSlider.max || '200');
    volumeSlider.style.setProperty('--control-value', String(shown));
    volumeSlider.setAttribute('aria-valuetext', `${shown}%`);
    const boosted = !playerVideo.muted && shown > 100;
    volumeSlider.classList.toggle('boosted', boosted);
    volBoostTag.classList.toggle('hidden', !boosted);
    if (boosted) volBoostTag.textContent = `${shown}%`;
    btnMute.classList.toggle('is-muted', playerVideo.muted || shown === 0);
  }

  // ---------- Live Timeshift (-10s / LIVE edge) ----------
  function getLiveEdgeTime() {
    if (hls && typeof hls.liveSyncPosition === 'number' && isFinite(hls.liveSyncPosition)) {
      return hls.liveSyncPosition;
    }
    const buf = playerVideo.buffered;
    if (buf && buf.length > 0) return buf.end(buf.length - 1);
    return playerVideo.currentTime;
  }

  let lastLiveEdgeText = '';
  function setLiveEdgeUI(behindSec) {
    const threshold = smoothBufferMode ? 34 : 14;
    const isBehind = behindSec > threshold;
    const baseLabel = smoothBufferMode ? 'স্মুথ ~২০s' : 'LIVE';
    const text = isBehind ? `-${Math.round(behindSec)}s · ${baseLabel}` : baseLabel;
    if (text === lastLiveEdgeText) return;
    lastLiveEdgeText = text;
    btnLiveEdge.classList.toggle('is-smooth', smoothBufferMode && !isBehind);
    btnLiveEdge.classList.toggle('is-live', !smoothBufferMode && !isBehind);
    btnLiveEdge.classList.toggle('behind', isBehind);
    liveEdgeLabel.textContent = text;
  }

  function rewindTenSeconds() {
    if (!playing) return;
    const buf = playerVideo.buffered;
    if (!buf || buf.length === 0) return;
    const earliest = buf.start(0) + 0.5;
    const target = Math.max(earliest, playerVideo.currentTime - 10);
    if (playerVideo.currentTime - target < 1.5) {
      showToast('রিওয়াইন্ড বাফার তৈরি হচ্ছে…');
      return;
    }
    try {
      playerVideo.currentTime = target;
      const behind = Math.max(0, getLiveEdgeTime() - target);
      setLiveEdgeUI(behind);
      showToast('১০ সেকেন্ড পেছনে');
    } catch (_) {}
  }

  function jumpToLiveEdge() {
    if (!playing) return;
    const edge = getLiveEdgeTime();
    try {
      if (isFinite(edge) && edge > 0) {
        playerVideo.currentTime = Math.max(0, edge - 0.5);
      }
      if (playerVideo.paused) playerVideo.play().catch(() => {});
      setLiveEdgeUI(0);
    } catch (_) {}
  }

  // ---------- Last-Channel Flip ("B" button like TV remote) ----------
  function flipToPreviousChannel() {
    if (!playing || !previousChannel || !previousChannel.url) {
      showToast('আগের কোনো চ্যানেল নেই');
      return;
    }
    const target = previousChannel;
    const idx = playList.findIndex((c) => c.url === target.url);
    if (idx >= 0) {
      playIndex = idx;
      playCurrent();
    } else {
      playList.unshift(target);
      playIndex = 0;
      playCurrent();
    }
  }

  // ---------- Quality Picker, Aspect Ratio, Sleep Timer, Stats HUD ----------
  function populateQualityPicker() {
    if (!hls || !hls.levels || hls.levels.length <= 1) {
      qualitySection.classList.add('hidden');
      return;
    }
    qualityChips.innerHTML = '';
    const autoBtn = document.createElement('button');
    autoBtn.type = 'button';
    autoBtn.className = 'ps-chip' + (hls.autoLevelEnabled ? ' active' : '');
    autoBtn.dataset.level = '-1';
    autoBtn.textContent = 'স্বয়ংক্রিয়';
    autoBtn.addEventListener('click', () => {
      if (!hls) return;
      hls.nextLevel = -1;
      refreshQualityActiveChip();
      showToast('কোয়ালিটি: স্বয়ংক্রিয়');
    });
    qualityChips.appendChild(autoBtn);

    const seenLabels = new Set();
    const sorted = hls.levels
      .map((lvl, idx) => ({ idx, h: lvl.height || 0, bw: lvl.bitrate || 0 }))
      .sort((a, b) => (b.h - a.h) || (b.bw - a.bw));

    for (const item of sorted) {
      const label = item.h > 0 ? `${item.h}p` : `${Math.round(item.bw / 1000)}k`;
      if (seenLabels.has(label)) continue;
      seenLabels.add(label);
      const btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'ps-chip';
      btn.dataset.level = String(item.idx);
      btn.textContent = label;
      btn.addEventListener('click', () => {
        if (!hls) return;
        hls.nextLevel = item.idx;
        refreshQualityActiveChip();
        showToast(`কোয়ালিটি: ${label}`);
      });
      qualityChips.appendChild(btn);
    }
    qualitySection.classList.remove('hidden');
    refreshQualityActiveChip();
  }

  function refreshQualityActiveChip() {
    if (!hls) return;
    const wanted = hls.autoLevelEnabled ? -1 : hls.nextLevel;
    for (const btn of qualityChips.querySelectorAll('.ps-chip')) {
      btn.classList.toggle('active', Number(btn.dataset.level) === wanted);
    }
  }

  const ASPECT_ORDER = ['contain', 'cover', '16:9', '4:3'];
  const ASPECT_LABELS = { contain: 'মানানসই', cover: 'পূর্ণ স্ক্রিন', '16:9': '১৬:৯', '4:3': '৪:৩' };

  function setAspectMode(mode, notify = false) {
    aspectMode = ASPECT_ORDER.includes(mode) ? mode : 'contain';
    playerVideo.classList.remove('aspect-cover', 'aspect-16-9', 'aspect-4-3');
    if (aspectMode === 'cover') playerVideo.classList.add('aspect-cover');
    else if (aspectMode === '16:9') playerVideo.classList.add('aspect-16-9');
    else if (aspectMode === '4:3') playerVideo.classList.add('aspect-4-3');
    for (const btn of aspectChips.querySelectorAll('.ps-chip')) {
      btn.classList.toggle('active', btn.dataset.aspect === aspectMode);
    }
    if (notify) showToast(`আকৃতি: ${ASPECT_LABELS[aspectMode]}`);
  }

  function cycleAspectMode() {
    const next = ASPECT_ORDER[(ASPECT_ORDER.indexOf(aspectMode) + 1) % ASPECT_ORDER.length];
    setAspectMode(next, true);
  }

  function setSleepTimer(minutes) {
    clearInterval(sleepInterval);
    sleepInterval = null;
    sleepRemainingSec = Math.max(0, Math.round(minutes * 60));
    for (const btn of sleepChips.querySelectorAll('.ps-chip')) {
      btn.classList.toggle('active', Number(btn.dataset.sleep) === minutes);
    }
    if (sleepRemainingSec === 0) {
      sleepBadge.classList.add('hidden');
      showToast('ঘুমের টাইমার বন্ধ');
      return;
    }
    const renderSleep = () => {
      const m = Math.floor(sleepRemainingSec / 60);
      const s = sleepRemainingSec % 60;
      sleepBadge.textContent = `☾ ${bnDigits(String(m).padStart(2, '0'))}:${bnDigits(String(s).padStart(2, '0'))}`;
      sleepBadge.classList.remove('hidden');
    };
    renderSleep();
    showToast(`ঘুমের টাইমার: ${bnDigits(minutes)} মিনিট`);
    sleepInterval = setInterval(async () => {
      sleepRemainingSec--;
      if (sleepRemainingSec <= 0) {
        clearInterval(sleepInterval);
        sleepInterval = null;
        sleepBadge.classList.add('hidden');
        for (const btn of sleepChips.querySelectorAll('.ps-chip')) {
          btn.classList.toggle('active', Number(btn.dataset.sleep) === 0);
        }
        if (playing) await closePlayer();
        if (mvActive) await closeMultiView(true);
        showToast('ঘুমের টাইমার শেষ — প্লেব্যাক বন্ধ হয়েছে');
      } else {
        renderSleep();
      }
    }, 1000);
  }

  function stopStatsLoop() {
    clearInterval(statsTimer);
    statsTimer = null;
    statsHud.classList.add('hidden');
    statsVisible = false;
    psStatsBtn.classList.remove('active');
  }

  function toggleStatsHud() {
    statsVisible = !statsVisible;
    psStatsBtn.classList.toggle('active', statsVisible);
    if (!statsVisible) {
      clearInterval(statsTimer);
      statsTimer = null;
      statsHud.classList.add('hidden');
      return;
    }
    lastStatsFrames = 0;
    lastStatsTs = performance.now();
    statsHud.classList.remove('hidden');
    const updateStats = () => {
      if (!playing || !statsVisible) return;
      const w = playerVideo.videoWidth || 0;
      const h = playerVideo.videoHeight || 0;
      let fpsStr = '—';
      if (typeof playerVideo.getVideoPlaybackQuality === 'function') {
        const q = playerVideo.getVideoPlaybackQuality();
        const now = performance.now();
        const dt = (now - lastStatsTs) / 1000;
        if (dt > 0.3 && lastStatsFrames > 0) {
          const fps = Math.round((q.totalVideoFrames - lastStatsFrames) / dt);
          if (fps > 0 && fps <= 120) fpsStr = `${fps} fps`;
        }
        lastStatsFrames = q.totalVideoFrames;
        lastStatsTs = now;
      }
      let bwStr = '';
      if (hls && hls.levels && hls.currentLevel >= 0 && hls.levels[hls.currentLevel]) {
        const bps = hls.levels[hls.currentLevel].bitrate || 0;
        if (bps > 0) bwStr = ` · ${(bps / 1_000_000).toFixed(1)} Mbps`;
      }
      let bufAhead = 0;
      const buf = playerVideo.buffered;
      if (buf && buf.length > 0) {
        bufAhead = Math.max(0, buf.end(buf.length - 1) - playerVideo.currentTime);
      }
      const resStr = w && h ? `${w}×${h}` : '…';
      const modeTag = smoothBufferMode ? 'স্মুথ (~২০s)' : 'লাইভ';
      statsHud.textContent = `${modeTag} · ${resStr} · ${fpsStr}${bwStr}\nবাফার ${bufAhead.toFixed(1)}s · শব্দ ${playerVideo.muted ? 0 : volumePct}%`;
    };
    updateStats();
    clearInterval(statsTimer);
    statsTimer = setInterval(updateStats, 1000);
  }

  function closeSettingsMenu() {
    settingsOpen = false;
    playerSettingsMenu.classList.add('hidden');
  }

  function toggleSettingsMenu() {
    settingsOpen = !settingsOpen;
    playerSettingsMenu.classList.toggle('hidden', !settingsOpen);
    if (settingsOpen) {
      refreshQualityActiveChip();
      showControlsTemporarily();
    }
  }

  // ---------- Zero-CPU Rust Recording & PNG Snapshot ----------
  function formatClock(sec) {
    const m = Math.floor(sec / 60);
    const s = sec % 60;
    return `${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`;
  }

  async function toggleRecordingSession() {
    if (!playing || !currentChannel) return;
    if (recordingActive) {
      await stopRecordingSession(false);
    } else {
      try {
        const title = parseChannelDisplay(currentChannel.title).clean;
        await invoke('start_recording', { url: currentChannel.url, channel: title });
        recordingActive = true;
        btnRecord.classList.add('recording');
        recTimeEl.textContent = '00:00';
        recTimeEl.classList.remove('hidden');
        showToast('রেকর্ডিং শুরু হয়েছে (~/Videos/Tarango)');
        clearInterval(recordingPollTimer);
        recordingPollTimer = setInterval(async () => {
          try {
            const st = await invoke('get_recording_status');
            if (!st.active) {
              recordingActive = false;
              btnRecord.classList.remove('recording');
              recTimeEl.classList.add('hidden');
              clearInterval(recordingPollTimer);
              return;
            }
            recTimeEl.textContent = formatClock(st.elapsed_secs || 0);
          } catch (_) {}
        }, 1000);
      } catch (err) {
        showToast(`রেকর্ড করা যায়নি: ${err}`);
      }
    }
  }

  async function stopRecordingSession(silent) {
    clearInterval(recordingPollTimer);
    recordingPollTimer = null;
    recordingActive = false;
    btnRecord.classList.remove('recording');
    recTimeEl.classList.add('hidden');
    try {
      const summary = await invoke('stop_recording');
      if (summary && !silent) {
        const mb = (summary.bytes_written / (1024 * 1024)).toFixed(1);
        showToast(`রেকর্ড সংরক্ষিত · ${mb} MB (~/Videos/Tarango)`);
      }
    } catch (_) {}
  }

  async function takeVideoSnapshot() {
    if (!playing || !currentChannel || !playerVideo.videoWidth || !playerVideo.videoHeight) {
      showToast('ভিডিও ফ্রেম প্রস্তুত নয়');
      return;
    }
    try {
      const canvas = document.createElement('canvas');
      canvas.width = playerVideo.videoWidth;
      canvas.height = playerVideo.videoHeight;
      const ctx = canvas.getContext('2d');
      ctx.drawImage(playerVideo, 0, 0, canvas.width, canvas.height);
      const dataUrl = canvas.toDataURL('image/png');
      const title = parseChannelDisplay(currentChannel.title).clean;
      await invoke('save_snapshot', { channel: title, pngBase64: dataUrl });
      showToast('স্ক্রিনশট সংরক্ষিত হয়েছে (~/Pictures/Tarango)');
    } catch (err) {
      showToast('স্ক্রিনশট নেওয়া যায়নি');
    }
  }

  // ---------- Quick Channel Drawer (Fullscreen [Tab] & Multi-View Slot Picker) ----------
  async function openQuickDrawer(targetSlot = null) {
    drawerTargetSlot = targetSlot;
    drawerOpen = true;
    closeSettingsMenu();
    qdTitle.textContent = targetSlot === null ? 'চ্যানেল তালিকা' : `স্ক্রিন ${bnDigits(targetSlot + 1)} · চ্যানেল বাছাই`;
    quickDrawer.classList.remove('hidden');
    qdSearch.value = '';
    setCursorHidden(false);
    clearTimeout(controlsTimer);

    // Fetch latest favorites in background for the Favorites drawer tab
    try {
      const favRes = await invoke('get_visible', {
        tab: GUIDE_FAV,
        query: '',
        recovery: false,
        global: playing ? playIsGlobal : globalMode,
        region: '',
        country: '',
      });
      drawerFavCache = favRes.channels || [];
    } catch (_) {
      drawerFavCache = [];
    }
    renderQuickDrawerList();
    requestAnimationFrame(() => qdSearch.focus());
  }

  function closeQuickDrawer() {
    if (!drawerOpen) return;
    drawerOpen = false;
    drawerTargetSlot = null;
    quickDrawer.classList.add('hidden');
    if (playing) showControlsTemporarily();
    if (mvActive) showMvControlsTemporarily();
  }

  function renderQuickDrawerList() {
    const q = qdSearch.value.trim().toLowerCase();
    let list = [];
    if (drawerTab === 'favs') {
      list = drawerFavCache;
    } else if (drawerTab === 'recent') {
      list = recentChannels;
    } else {
      list = playing && playList.length > 0 ? playList : rows;
    }

    const filtered = q
      ? list.filter((c) => (c.title || '').toLowerCase().includes(q) || (c.country || '').toLowerCase().includes(q))
      : list;

    qdList.innerHTML = '';
    if (filtered.length === 0) {
      const empty = document.createElement('div');
      empty.className = 'qd-empty';
      empty.textContent = 'কোনো চ্যানেল পাওয়া যায়নি।';
      qdList.appendChild(empty);
      return;
    }

    const activeUrl = drawerTargetSlot === null
      ? (currentChannel ? currentChannel.url : null)
      : (mvSlots[drawerTargetSlot] && mvSlots[drawerTargetSlot].channel ? mvSlots[drawerTargetSlot].channel.url : null);

    const limit = Math.min(filtered.length, 150);
    for (let i = 0; i < limit; i++) {
      const ch = filtered[i];
      const isCur = ch.url === activeUrl;
      const item = document.createElement('button');
      item.type = 'button';
      item.className = 'qd-item' + (isCur ? ' active' : '');
      item.setAttribute('role', 'option');
      item.setAttribute('aria-selected', String(isCur));
      const clean = parseChannelDisplay(ch.title).clean;
      item.innerHTML =
        `<span class="qd-idx">${bnDigits(i + 1)}</span>` +
        `<span class="qd-name"></span>` +
        (isCur ? '<span class="qd-live-dot" aria-hidden="true"></span>' : '');
      item.querySelector('.qd-name').textContent = clean;
      item.addEventListener('click', () => {
        if (drawerTargetSlot !== null && mvActive) {
          const slotIdx = drawerTargetSlot;
          closeQuickDrawer();
          loadMultiViewSlot(slotIdx, ch);
        } else if (playing) {
          const foundIdx = playList.findIndex((c) => c.url === ch.url);
          if (foundIdx >= 0) {
            playIndex = foundIdx;
          } else {
            playList = filtered.slice();
            playIndex = i;
          }
          closeQuickDrawer();
          playCurrent();
        }
      });
      qdList.appendChild(item);
    }
  }

  // ---------- Multi-View Split Screen (2 or 4 Simultaneous Live Channels) ----------
  function showMvControlsTemporarily() {
    multiViewOverlay.classList.add('show-controls');
    multiViewOverlay.classList.remove('cursor-hidden');
    getCurrentWindow().setCursorVisible(true).catch(() => {});
    clearTimeout(mvControlsTimer);
    mvControlsTimer = setTimeout(() => {
      if (drawerOpen) return;
      multiViewOverlay.classList.remove('show-controls');
      if (mvActive) {
        multiViewOverlay.classList.add('cursor-hidden');
        getCurrentWindow().setCursorVisible(false).catch(() => {});
      }
    }, 1500);
  }

  function destroyMvSlotStream(slotIdx) {
    const slot = mvSlots[slotIdx];
    if (!slot) return;
    if (slot.hls) {
      try { slot.hls.destroy(); } catch (_) {}
      slot.hls = null;
    }
    if (slot.videoEl) {
      slot.videoEl.pause();
      slot.videoEl.removeAttribute('src');
      slot.videoEl.load();
    }
  }

  function updateMvAudioFocus(activeIdx) {
    mvAudioSlot = activeIdx;
    for (let i = 0; i < mvCount; i++) {
      const slot = mvSlots[i];
      if (!slot) continue;
      const isFocused = i === mvAudioSlot;
      slot.slotEl.classList.toggle('audio-active', isFocused);
      if (slot.videoEl) {
        slot.videoEl.muted = !isFocused;
        slot.videoEl.volume = 1.0;
      }
      const badge = slot.slotEl.querySelector('.mv-audio-icon');
      if (badge) badge.textContent = isFocused ? '🔊' : '';
    }
  }

  function loadMultiViewSlot(slotIdx, ch) {
    const slot = mvSlots[slotIdx];
    if (!slot) return;
    destroyMvSlotStream(slotIdx);
    slot.channel = ch;

    const emptyBtn = slot.slotEl.querySelector('.mv-slot-empty-btn');
    const titleSpan = slot.slotEl.querySelector('.mv-slot-title');
    if (!ch) {
      slot.videoEl.classList.add('hidden');
      if (emptyBtn) emptyBtn.classList.remove('hidden');
      if (titleSpan) titleSpan.textContent = `স্ক্রিন ${bnDigits(slotIdx + 1)}`;
      return;
    }

    slot.videoEl.classList.remove('hidden');
    if (emptyBtn) emptyBtn.classList.add('hidden');
    if (titleSpan) titleSpan.textContent = `${bnDigits(slotIdx + 1)} · ${parseChannelDisplay(ch.title).clean}`;
    slot.videoEl.muted = slotIdx !== mvAudioSlot;

    const proxiedHls = streamProxyUrl(ch.url, { mode: 'hls' });
    const proxiedDirect = streamProxyUrl(ch.url);
    const isHls = /\.m3u8?(\?|$)/i.test(ch.url) || !isLikelyDirectNonHls(ch.url);
    if (isHls && window.Hls && window.Hls.isSupported()) {
      let mvMediaRec = 0;
      let mvLastRecAt = 0;
      let mvNetRec = 0;
      const inst = new window.Hls(buildHlsConfig(true));
      inst.on(window.Hls.Events.ERROR, (_e, data) => {
        if (!data.fatal || !mvActive || slot.hls !== inst) return;
        const code = data.response ? Number(data.response.code) : 0;
        if (
          data.details === window.Hls.ErrorDetails.MANIFEST_PARSING_ERROR ||
          (data.details === window.Hls.ErrorDetails.MANIFEST_LOAD_ERROR && code === 415)
        ) {
          try { inst.destroy(); } catch (_) {}
          slot.hls = null;
          slot.videoEl.src = proxiedDirect;
          slot.videoEl.play().catch(() => {});
          return;
        }
        if (data.type === window.Hls.ErrorTypes.MEDIA_ERROR) {
          const now = Date.now();
          if (now - mvLastRecAt > 15000) mvMediaRec = 0;
          mvLastRecAt = now;
          mvMediaRec++;
          if (mvMediaRec === 1) inst.recoverMediaError();
          else if (mvMediaRec === 2) { inst.swapAudioCodec(); inst.recoverMediaError(); }
          else if (mvMediaRec === 3) {
            setTimeout(() => { if (mvActive && slot.channel === ch) loadMultiViewSlot(slotIdx, ch); }, 1000);
          }
        } else if (data.type === window.Hls.ErrorTypes.NETWORK_ERROR) {
          if (code === 401 || code === 403 || code === 404 || code === 410) {
            setTimeout(() => { if (mvActive && slot.channel === ch) loadMultiViewSlot(slotIdx, ch); }, 800);
            return;
          }
          if (mvNetRec < 2) {
            mvNetRec++;
            setTimeout(() => {
              if (mvActive && slot.hls === inst) {
                try { inst.startLoad(); } catch (_) {}
              }
            }, mvNetRec === 1 ? 600 : 1800);
          }
        }
      });
      inst.on(window.Hls.Events.LEVEL_UPDATED, (_e, data) => {
        if (mvActive && slot.hls === inst) {
          clampSmoothWindowLatency(inst, data && data.details);
        }
      });
      inst.on(window.Hls.Events.FRAG_BUFFERED, () => { mvNetRec = 0; });
      inst.loadSource(proxiedHls);
      inst.attachMedia(slot.videoEl);
      inst.on(window.Hls.Events.MANIFEST_PARSED, () => {
        slot.videoEl.play().catch(() => {});
      });
      slot.hls = inst;
    } else {
      slot.videoEl.src = proxiedDirect;
      slot.videoEl.play().catch(() => {});
    }
  }

  function renderMultiViewGrid(seedChannels = null) {
    mvGrid.classList.toggle('layout-2', mvCount === 2);
    mvGrid.classList.toggle('layout-4', mvCount === 4);
    mvBtn2.classList.toggle('active', mvCount === 2);
    mvBtn4.classList.toggle('active', mvCount === 4);

    // Destroy excess slots when switching 4 -> 2
    for (let i = mvCount; i < 4; i++) {
      destroyMvSlotStream(i);
      if (mvSlots[i] && mvSlots[i].slotEl.parentNode === mvGrid) {
        mvGrid.removeChild(mvSlots[i].slotEl);
      }
      mvSlots[i] = null;
    }
    if (mvAudioSlot >= mvCount) mvAudioSlot = 0;

    // Candidate pool to fill new slots cleanly without duplicates
    const usedUrls = new Set(mvSlots.filter(Boolean).map((s) => s.channel && s.channel.url).filter(Boolean));
    const pool = [...(seedChannels || []), ...recentChannels, ...rows];

    for (let i = 0; i < mvCount; i++) {
      if (mvSlots[i]) continue;
      const slotEl = document.createElement('div');
      slotEl.className = 'mv-slot';

      const videoEl = document.createElement('video');
      videoEl.className = 'mv-video hidden';
      videoEl.autoplay = true;
      videoEl.playsInline = true;
      videoEl.muted = i !== mvAudioSlot;
      videoEl.addEventListener('ended', () => {
        const s = mvSlots[i];
        if (mvActive && s && s.channel) {
          setTimeout(() => {
            if (mvActive && mvSlots[i] && mvSlots[i].channel === s.channel) {
              loadMultiViewSlot(i, s.channel);
            }
          }, 800);
        }
      });

      const emptyBtn = document.createElement('button');
      emptyBtn.type = 'button';
      emptyBtn.className = 'mv-slot-empty-btn';
      emptyBtn.textContent = `+ স্ক্রিন ${bnDigits(i + 1)} চ্যানেল বাছাই করুন`;
      emptyBtn.addEventListener('click', (e) => {
        e.stopPropagation();
        openQuickDrawer(i);
      });

      const label = document.createElement('div');
      label.className = 'mv-slot-label';
      label.innerHTML = `<span class="mv-audio-icon"></span><span class="mv-slot-title">স্ক্রিন ${bnDigits(i + 1)}</span>`;

      const actions = document.createElement('div');
      actions.className = 'mv-slot-actions';

      const pickBtn = document.createElement('button');
      pickBtn.type = 'button';
      pickBtn.className = 'ctrl-btn';
      pickBtn.title = 'চ্যানেল বদলান';
      pickBtn.innerHTML = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><path d="M4 7h16M4 12h12M4 17h16"/></svg>';
      pickBtn.addEventListener('click', (e) => {
        e.stopPropagation();
        openQuickDrawer(i);
      });

      const expandBtn = document.createElement('button');
      expandBtn.type = 'button';
      expandBtn.className = 'ctrl-btn';
      expandBtn.title = 'পূর্ণ স্ক্রিনে দেখুন';
      expandBtn.innerHTML = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M8 3H5a2 2 0 0 0-2 2v3M21 8V5a2 2 0 0 0-2-2h-3M3 16v3a2 2 0 0 0 2 2h3M16 21h3a2 2 0 0 0 2-2v-3"/></svg>';
      expandBtn.addEventListener('click', (e) => {
        e.stopPropagation();
        expandMvSlotToPlayer(i);
      });

      const clearBtn = document.createElement('button');
      clearBtn.type = 'button';
      clearBtn.className = 'ctrl-btn';
      clearBtn.title = 'বন্ধ করুন';
      clearBtn.innerHTML = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.1" stroke-linecap="round"><path d="M18 6L6 18M6 6l12 12"/></svg>';
      clearBtn.addEventListener('click', (e) => {
        e.stopPropagation();
        loadMultiViewSlot(i, null);
      });

      actions.append(pickBtn, expandBtn, clearBtn);
      slotEl.append(videoEl, emptyBtn, label, actions);

      slotEl.addEventListener('click', () => updateMvAudioFocus(i));
      slotEl.addEventListener('dblclick', () => expandMvSlotToPlayer(i));

      mvGrid.appendChild(slotEl);
      mvSlots[i] = { channel: null, videoEl, hls: null, slotEl };

      const candidate = pool.find((c) => c && c.url && !usedUrls.has(c.url));
      if (candidate) {
        usedUrls.add(candidate.url);
        loadMultiViewSlot(i, candidate);
      }
    }
    updateMvAudioFocus(mvAudioSlot);
  }

  function expandMvSlotToPlayer(slotIdx) {
    const slot = mvSlots[slotIdx];
    if (!slot || !slot.channel) return;
    const ch = slot.channel;
    const activeChannels = mvSlots.filter((s) => s && s.channel).map((s) => s.channel);
    const list = rows.some((r) => r.url === ch.url) ? rows : activeChannels;
    const idx = Math.max(0, list.findIndex((c) => c.url === ch.url));
    closeMultiView(false);
    openPlayer(idx, list, globalMode);
  }

  async function openMultiView(count = 2, seedChannel = null) {
    const seeds = [];
    if (seedChannel) seeds.push(seedChannel);
    if (playing) {
      if (currentChannel && !seeds.some((c) => c.url === currentChannel.url)) {
        seeds.push(currentChannel);
      }
      await closePlayer(false);
    }
    mvCount = count === 4 ? 4 : 2;
    mvAudioSlot = 0;
    mvActive = true;
    syncVideoActiveBodyClass();
    invoke('set_playback_active', { active: true });
    multiViewOverlay.classList.remove('hidden');
    renderMultiViewGrid(seeds);
    showMvControlsTemporarily();
  }

  async function closeMultiView(resumeScanning = true) {
    if (!mvActive) return;
    mvActive = false;
    syncVideoActiveBodyClass();
    clearTimeout(mvControlsTimer);
    closeQuickDrawer();
    multiViewOverlay.classList.remove('cursor-hidden');
    getCurrentWindow().setCursorVisible(true).catch(() => {});
    for (let i = 0; i < 4; i++) {
      destroyMvSlotStream(i);
      mvSlots[i] = null;
    }
    mvGrid.innerHTML = '';
    multiViewOverlay.classList.add('hidden');
    if (resumeScanning) {
      await invoke('set_playback_active', { active: false });
      await refreshVisible(false);
    }
  }

  playerVideo.addEventListener('playing', () => {
    if (!playing || !currentChannel) return;
    markVideoLiveFrame();
    if (!healthyPlaySince) healthyPlaySince = Date.now();
    btnPlayPause.classList.remove('is-paused');
    recordWatchedChannel(currentChannel, playIsGlobal);
    invoke('playback_success', { url: currentChannel.url, global: playIsGlobal });
  });

  playerVideo.addEventListener('timeupdate', () => {
    if (!playing || !currentChannel) return;
    if (isBuffering && playerVideo.currentTime > lastVideoTime + 0.05) {
      hideBufferPill();
    }
    if (!hasFirstFrame && playerVideo.readyState >= 2) {
      markVideoLiveFrame();
    }
    const now = Date.now();
    if (now - lastLiveCheckTs >= 1000) {
      lastLiveCheckTs = now;
      const behind = Math.max(0, getLiveEdgeTime() - playerVideo.currentTime);
      setLiveEdgeUI(behind);
    }
  });

  playerVideo.addEventListener('waiting', () => {
    if (!playing || playFailed || !hasFirstFrame) return;
    scheduleBufferPill('অপেক্ষা করুন…', 450);
  });

  playerVideo.addEventListener('pause', () => {
    btnPlayPause.classList.add('is-paused');
    hideBufferPill();
  });

  // Live IPTV streams occasionally emit #EXT-X-ENDLIST or TCP EOF on encoder reset —
  // never stop playback dead! Transparently reconnect a fresh session immediately.
  playerVideo.addEventListener('ended', () => {
    if (!playing || playFailed || userPaused) return;
    if (!reconnectCurrentStream(playToken, 'ended')) {
      handleStreamUnavailable(playToken);
    }
  });

  playerVideo.addEventListener('error', () => {
    if (!playing || hls) return;
    if (!reconnectCurrentStream(playToken, 'direct_error')) {
      handleStreamUnavailable(playToken);
    }
  });

  async function handleStreamUnavailable(token) {
    if (token !== playToken || !playing) return;
    stopStallWatchdog();
    hideBufferPill();
    if (currentChannel) {
      invoke('playback_failure', { url: currentChannel.url, global: playIsGlobal });
    }
    if (backupQueue.length === 0 && backupsPromise) {
      try {
        await backupsPromise;
      } catch (_) {}
      backupsPromise = null;
      if (token !== playToken || !playing) return;
    }
    if (backupQueue.length > 0) {
      const nextBackup = backupQueue.shift();
      startChannelStream(nextBackup, ++playToken);
      return;
    }
    playFailed = true;
    showPlayerStatus('চ্যানেলটি এখন চলছে না। আবার চেষ্টা করতে এখানে বা OK চাপুন।');
  }

  function zapChannel(delta) {
    if (playList.length === 0) return;
    playIndex = (playIndex + delta + playList.length) % playList.length;
    const target = playList[playIndex];

    // Instant 0ms visual feedback on every Up/Down press
    const targetTitle = parseChannelDisplay(target.title).clean;
    playerNowTitle.textContent = `${bnDigits(playIndex + 1)}.  ${targetTitle}`;
    showBanner(`${bnDigits(playIndex + 1)}.  ${targetTitle}`);

    const now = Date.now();
    const elapsed = now - lastZapAt;
    lastZapAt = now;

    clearTimeout(zapDebounceTimer);
    if (elapsed > 140) {
      // Single zap: load immediately (0ms delay), hitting Rust RAM pre-warm cache
      playCurrent();
    } else {
      // Rapid multi-channel surfing: coalesce until tapping pauses (110ms)
      zapDebounceTimer = setTimeout(() => {
        if (playing) playCurrent();
      }, 110);
    }
  }

  function nextChannel() {
    zapChannel(1);
  }

  function prevChannel() {
    zapChannel(-1);
  }

  function showBanner(text) {
    channelBanner.textContent = text;
    channelBanner.classList.remove('hidden');
    clearTimeout(bannerTimer);
    bannerTimer = setTimeout(() => channelBanner.classList.add('hidden'), 1500);
  }

  function showPlayerStatus(text) {
    playerStatus.textContent = text;
    playerStatus.classList.remove('hidden');
  }

  function hidePlayerStatus() {
    playerStatus.classList.add('hidden');
  }

  function onNumberDigit(digit) {
    numberBuffer += String(digit);
    numberEntry.textContent = bnDigits(numberBuffer);
    numberEntry.classList.remove('hidden');
    clearTimeout(numberTimer);
    numberTimer = setTimeout(() => {
      const num = parseInt(numberBuffer, 10);
      numberBuffer = '';
      numberEntry.classList.add('hidden');
      if (num >= 1 && num <= playList.length) {
        playIndex = num - 1;
        playCurrent();
      } else {
        showBanner(`${bnDigits(num)} নম্বরে চ্যানেল নেই`);
      }
    }, 1500);
  }

  async function setCursorHidden(hidden) {
    playerOverlay.classList.toggle('cursor-hidden', hidden);
    try {
      await getCurrentWindow().setCursorVisible(!hidden);
    } catch (_) {}
  }

  function showControlsTemporarily() {
    playerOverlay.classList.add('show-controls');
    setCursorHidden(false);
    clearTimeout(controlsTimer);
    controlsTimer = setTimeout(() => {
      if (settingsOpen || drawerOpen) return;
      playerOverlay.classList.remove('show-controls');
      if (playing) setCursorHidden(true);
    }, 1500);
  }

  async function toggleFullscreen() {
    try {
      const win = getCurrentWindow();
      const fs = await win.isFullscreen();
      await win.setFullscreen(!fs);
    } catch (_) {}
  }

  playerStatus.addEventListener('click', () => {
    if (playFailed) playCurrent();
  });
  playerOverlay.addEventListener('mousemove', showControlsTemporarily);
  playerOverlay.addEventListener('mousedown', showControlsTemporarily);
  playerOverlay.addEventListener('mouseleave', () => setCursorHidden(false));
  window.addEventListener('blur', () => setCursorHidden(false));
  playerVideo.addEventListener('dblclick', toggleFullscreen);
  btnBack.addEventListener('click', () => closePlayer(true));
  btnPlayerFav.addEventListener('click', toggleCurrentPlayerFavorite);
  btnLiveEdge.addEventListener('click', toggleSmoothBufferMode);
  btnRewind10.addEventListener('click', rewindTenSeconds);
  btnPrevCh.addEventListener('click', prevChannel);
  btnNextCh.addEventListener('click', nextChannel);
  btnQuickDrawer.addEventListener('click', () => {
    if (drawerOpen) closeQuickDrawer();
    else openQuickDrawer(null);
  });
  btnPlayPause.addEventListener('click', () => {
    if (playerVideo.paused) {
      userPaused = false;
      playerVideo.play().catch(() => {});
    } else {
      userPaused = true;
      playerVideo.pause();
    }
  });
  btnMute.addEventListener('click', () => {
    if (playerVideo.muted || volumePct === 0) {
      applyVolumePct(volumePct > 0 ? volumePct : 80);
    } else {
      playerVideo.muted = true;
      syncVolumeUI();
    }
  });
  volumeSlider.addEventListener('input', () => {
    applyVolumePct(Number(volumeSlider.value));
  });
  syncVolumeUI();

  btnRecord.addEventListener('click', toggleRecordingSession);
  btnPlayerSettings.addEventListener('click', (e) => {
    e.stopPropagation();
    toggleSettingsMenu();
  });
  if (bufferModeChips) {
    bufferModeChips.addEventListener('click', (e) => {
      const btn = e.target.closest('.ps-chip');
      if (btn) setSmoothBufferMode(btn.dataset.buffer === 'smooth', { notify: true, reload: true });
    });
  }
  aspectChips.addEventListener('click', (e) => {
    const btn = e.target.closest('.ps-chip');
    if (btn) setAspectMode(btn.dataset.aspect, true);
  });
  sleepChips.addEventListener('click', (e) => {
    const btn = e.target.closest('.ps-chip');
    if (btn) setSleepTimer(Number(btn.dataset.sleep));
  });
  psSnapshotBtn.addEventListener('click', () => {
    closeSettingsMenu();
    takeVideoSnapshot();
  });
  psMultiViewBtn.addEventListener('click', () => {
    closeSettingsMenu();
    openMultiView(2, currentChannel);
  });
  psStatsBtn.addEventListener('click', () => {
    toggleStatsHud();
  });
  psShortcutsBtn.addEventListener('click', () => {
    closeSettingsMenu();
    shortcutsDialog.showModal();
  });

  // Dismiss player settings menu on outside click
  playerOverlay.addEventListener('pointerdown', (e) => {
    if (settingsOpen && !playerSettingsMenu.contains(e.target) && !btnPlayerSettings.contains(e.target)) {
      closeSettingsMenu();
    }
    if (drawerOpen && !quickDrawer.contains(e.target) && !btnQuickDrawer.contains(e.target)) {
      closeQuickDrawer();
    }
  });

  // Quick Drawer interactions
  qdClose.addEventListener('click', closeQuickDrawer);
  for (const tabBtn of quickDrawer.querySelectorAll('.qd-tab')) {
    tabBtn.addEventListener('click', () => {
      drawerTab = tabBtn.dataset.qtab;
      for (const b of quickDrawer.querySelectorAll('.qd-tab')) {
        b.classList.toggle('active', b === tabBtn);
      }
      renderQuickDrawerList();
    });
  }
  qdSearch.addEventListener('input', renderQuickDrawerList);
  qdSearch.addEventListener('keydown', (e) => {
    if (e.key === 'Escape' || e.key === 'Tab') {
      e.preventDefault();
      e.stopPropagation();
      closeQuickDrawer();
    } else if (e.key === 'Enter') {
      const first = qdList.querySelector('.qd-item');
      if (first) {
        e.preventDefault();
        first.click();
      }
    }
  });

  // Multi-View controls
  multiViewOverlay.addEventListener('mousemove', showMvControlsTemporarily);
  multiViewOverlay.addEventListener('mousedown', showMvControlsTemporarily);
  mvBtn2.addEventListener('click', () => {
    mvCount = 2;
    renderMultiViewGrid();
  });
  mvBtn4.addEventListener('click', () => {
    mvCount = 4;
    renderMultiViewGrid();
  });
  mvCloseBtn.addEventListener('click', () => closeMultiView(true));

  btnPip.addEventListener('click', detachToPip);
  btnFullscreen.addEventListener('click', toggleFullscreen);

  // ---------- Keyboard Shortcuts (Matches README + Android TV Remote) ----------
  function moveGridFocus(dir) {
    const children = Array.from(gridEl.children);
    if (children.length === 0) return;
    const active = document.activeElement;
    const idx = children.indexOf(active);
    if (idx < 0) {
      children[0].focus();
      return;
    }

    const firstTop = children[0].offsetTop;
    let cols = 1;
    while (cols < children.length && children[cols].offsetTop === firstTop) cols++;

    let target = idx;
    if (dir === 'right') target = Math.min(children.length - 1, idx + 1);
    else if (dir === 'left') {
      if (idx % cols === 0) {
        const selectedCat = categoryBar.querySelector('.cat-btn.selected') || categoryBar.children[0];
        if (selectedCat) selectedCat.focus();
        return;
      }
      target = Math.max(0, idx - 1);
    } else if (dir === 'down') target = Math.min(children.length - 1, idx + cols);
    else if (dir === 'up') target = Math.max(0, idx - cols);

    children[target].focus();
  }

  document.addEventListener('keydown', async (e) => {
    if (optionsDialog.open || sourcesDialog.open || shortcutsDialog.open) return;

    if (document.activeElement === qdSearch) {
      return;
    }

    if (e.key === '?' && document.activeElement !== searchInput && document.activeElement !== countrySearchInput) {
      e.preventDefault();
      closeSettingsMenu();
      shortcutsDialog.showModal();
      return;
    }

    if (mvActive) {
      showMvControlsTemporarily();
      if (e.key === 'Escape') {
        e.preventDefault();
        if (drawerOpen) closeQuickDrawer();
        else await closeMultiView(true);
      } else if (e.key >= '1' && e.key <= '4') {
        const slotIdx = Number(e.key) - 1;
        if (slotIdx < mvCount) {
          e.preventDefault();
          updateMvAudioFocus(slotIdx);
          showToast(`স্ক্রিন ${bnDigits(slotIdx + 1)} শব্দ চালু`);
        }
      } else if (e.key === 'v' || e.key === 'V') {
        e.preventDefault();
        mvCount = mvCount === 2 ? 4 : 2;
        renderMultiViewGrid();
      } else if (e.key === 'f' || e.key === 'F' || e.key === 'F11') {
        e.preventDefault();
        toggleFullscreen();
      }
      return;
    }

    if (playing) {
      showControlsTemporarily();
      if (e.key === 'Tab') {
        e.preventDefault();
        if (drawerOpen) closeQuickDrawer();
        else openQuickDrawer(null);
      } else if (e.key === 'Escape' || e.key === 'Backspace') {
        e.preventDefault();
        if (drawerOpen) {
          closeQuickDrawer();
          return;
        }
        if (settingsOpen) {
          closeSettingsMenu();
          return;
        }
        try {
          const win = getCurrentWindow();
          if (await win.isFullscreen()) {
            await win.setFullscreen(false);
            return;
          }
        } catch (_) {}
        await closePlayer(true);
      } else if (e.key === 'ArrowUp' || e.key === 'PageUp' || e.key === '[') {
        e.preventDefault();
        prevChannel();
      } else if (e.key === 'ArrowDown' || e.key === 'PageDown' || e.key === ']') {
        e.preventDefault();
        nextChannel();
      } else if (e.key === 'h' || e.key === 'H' || e.key === '*') {
        e.preventDefault();
        toggleCurrentPlayerFavorite();
      } else if (e.key === 'b' || e.key === 'B') {
        e.preventDefault();
        flipToPreviousChannel();
      } else if (e.key === 'j' || e.key === 'J') {
        e.preventDefault();
        rewindTenSeconds();
      } else if (e.key === 'l' || e.key === 'L') {
        e.preventDefault();
        jumpToLiveEdge();
      } else if (e.key === 'd' || e.key === 'D') {
        e.preventDefault();
        toggleSmoothBufferMode();
      } else if (e.key === 'a' || e.key === 'A') {
        e.preventDefault();
        cycleAspectMode();
      } else if (e.key === 'i' || e.key === 'I') {
        e.preventDefault();
        toggleStatsHud();
      } else if (e.key === 'r' || e.key === 'R') {
        e.preventDefault();
        toggleRecordingSession();
      } else if (e.key === 's' || e.key === 'S') {
        e.preventDefault();
        takeVideoSnapshot();
      } else if (e.key === 'v' || e.key === 'V') {
        e.preventDefault();
        openMultiView(2, currentChannel);
      } else if (e.key === 'Enter') {
        e.preventDefault();
        if (playFailed) playCurrent();
        else if (currentChannel) showBanner(`${bnDigits(playIndex + 1)}.  ${parseChannelDisplay(currentChannel.title).clean}`);
      } else if (e.key === ' ') {
        e.preventDefault();
        if (playerVideo.paused) {
          userPaused = false;
          playerVideo.play().catch(() => {});
        } else {
          userPaused = true;
          playerVideo.pause();
        }
      } else if (e.key === 'm' || e.key === 'M') {
        e.preventDefault();
        if (playerVideo.muted || volumePct === 0) applyVolumePct(volumePct > 0 ? volumePct : 80);
        else { playerVideo.muted = true; syncVolumeUI(); }
      } else if (e.key === 'ArrowLeft') {
        e.preventDefault();
        applyVolumePct((playerVideo.muted ? 0 : volumePct) - 10);
      } else if (e.key === 'ArrowRight') {
        e.preventDefault();
        applyVolumePct((playerVideo.muted ? 0 : volumePct) + 10);
      } else if (e.key === 'f' || e.key === 'F' || e.key === 'F11') {
        e.preventDefault();
        toggleFullscreen();
      } else if (e.key === 'p' || e.key === 'P') {
        e.preventDefault();
        detachToPip();
      } else if (e.key >= '0' && e.key <= '9') {
        e.preventDefault();
        onNumberDigit(Number(e.key));
      }
      return;
    }

    if (document.activeElement === searchInput || document.activeElement === countrySearchInput) {
      if (e.key === 'Escape') {
        e.preventDefault();
        if (document.activeElement === countrySearchInput) {
          closeCountryPopover();
          countryTrigger.focus();
        } else if (searchInput.value) {
          clearSearchBtn.click();
        } else {
          searchInput.blur();
        }
      }
      return;
    }

    if (e.key === 'Escape') {
      if (countryPopoverOpen) {
        e.preventDefault();
        closeCountryPopover();
      } else if (query) {
        e.preventDefault();
        clearSearchBtn.click();
      } else if (globalMode && (globalCountry || globalRegion)) {
        e.preventDefault();
        globalCountry = '';
        globalRegion = '';
        updateCountryTrigger();
        await refreshVisible(true);
      } else if (currentTab !== GUIDE_ALL || recovery) {
        e.preventDefault();
        await selectTab(GUIDE_ALL, false);
      } else if (globalMode) {
        e.preventDefault();
        await toggleGlobalMode();
      }
    } else if (e.key === '/' || (e.ctrlKey && e.key.toLowerCase() === 'f')) {
      e.preventDefault();
      searchInput.focus();
    } else if (e.key === 'g' || e.key === 'G') {
      e.preventDefault();
      await toggleGlobalMode();
    } else if (e.key === 'v' || e.key === 'V') {
      e.preventDefault();
      openMultiView(2);
    } else if (document.activeElement && categoryBar.contains(document.activeElement)) {
      const cats = Array.from(categoryBar.querySelectorAll('.cat-btn'));
      const idx = cats.indexOf(document.activeElement);
      if (e.key === 'ArrowDown') {
        e.preventDefault();
        cats[Math.min(cats.length - 1, idx + 1)].focus();
      } else if (e.key === 'ArrowUp') {
        e.preventDefault();
        cats[Math.max(0, idx - 1)].focus();
      } else if (e.key === 'ArrowRight' && gridEl.children.length > 0) {
        e.preventDefault();
        gridEl.children[0].focus();
      }
    } else if (e.key === 'ArrowRight') {
      e.preventDefault();
      moveGridFocus('right');
    } else if (e.key === 'ArrowLeft') {
      e.preventDefault();
      moveGridFocus('left');
    } else if (e.key === 'ArrowDown') {
      e.preventDefault();
      moveGridFocus('down');
    } else if (e.key === 'ArrowUp') {
      e.preventDefault();
      moveGridFocus('up');
    }
  });

  // ---------- Bootstrap ----------
  async function init() {
    installDialogLightDismissFallback();
    loadHistoryState();
    const boot = await invoke('get_bootstrap');
    proxyPort = boot.proxy_port;
    localTabs = boot.tabs || [];
    globalTabs = boot.global_tabs || localTabs;
    rows = boot.channels || [];
    repoStatus = boot.status || repoStatus;

    buildSidebar();
    renderGrid(true);
    renderHeaderAndEmpty();

    await listen('channels-updated', (event) => {
      if (Boolean(event.payload) === globalMode) {
        refreshStatusOnly();
      }
    });

    window.addEventListener('storage', (ev) => {
      if (ev.key === STORAGE_SMOOTH_MODE && ev.newValue !== null) {
        setSmoothBufferMode(ev.newValue === 'true', { notify: false, reload: false });
      }
    });

    await listen('pip-restore', (event) => {
      const s = event.payload;
      if (!s || !s.channels || s.channels.length === 0) return;
      if (typeof s.smooth_mode === 'boolean' && s.smooth_mode !== smoothBufferMode) {
        setSmoothBufferMode(s.smooth_mode, { notify: false, reload: false });
      }
      const pct = typeof s.volume === 'number' ? Math.round(s.volume * 100) : 100;
      if (s.muted) {
        volumePct = pct;
        playerVideo.muted = true;
        syncVolumeUI();
      } else {
        applyVolumePct(pct);
      }
      openPlayer(s.index, s.channels, !!s.global);
    });

    await listen('pip-closed', () => {
      if (!playing && !mvActive) scheduleRefresh();
    });

    setInterval(() => {
      if (!playing && !mvActive) refreshStatusOnly();
    }, 1500);
  }

  init().catch((err) => {
    console.error('Tarango init failed:', err);
    statusEl.textContent = 'অ্যাপ চালু করতে সমস্যা হয়েছে।';
    statusEl.classList.remove('hidden');
  });
})();
