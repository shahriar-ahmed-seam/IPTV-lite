/* Tarango Desktop (Rust + Tauri v2) — Exact 1:1 Android UI + Global Mode + Detached PiP */
(function () {
  'use strict';

  const invoke = window.__TAURI__.core.invoke;
  const listen = window.__TAURI__.event.listen;
  const getCurrentWindow = window.__TAURI__.window.getCurrentWindow;

  const GUIDE_ALL = 'সব চ্যানেল';
  const GUIDE_FAV = 'পছন্দের';

  const STAR_SVG = '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M12 17.27L18.18 21l-1.64-7.03L22 9.24l-7.19-.61L12 2 9.19 8.63 2 9.24l5.46 4.73L5.82 21z"/></svg>';
  const PLAY_SVG = '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M8 5.14v14l11-7-11-7z"/></svg>';

  // Crisp SF-Symbol-inspired inline SVG icons for every Local & Global category
  function categoryIconSvg(name) {
    const stroke = 'fill="none" stroke="currentColor" stroke-width="1.85" stroke-linecap="round" stroke-linejoin="round"';
    if (name === GUIDE_ALL) return `<svg viewBox="0 0 24 24" ${stroke}><rect x="3" y="4" width="18" height="13" rx="2.5"/><path d="M8 21h8M12 17v4"/></svg>`;
    if (name === GUIDE_FAV) return `<svg viewBox="0 0 24 24" ${stroke}><path d="m12 3 2.8 5.7 6.2.9-4.5 4.4 1.1 6.2L12 17.3 6.4 20.2l1.1-6.2L3 9.6l6.2-.9L12 3z"/></svg>`;
    if (name.includes('খবর') || name.includes('সংবাদ')) return `<svg viewBox="0 0 24 24" ${stroke}><path d="M4 6a2 2 0 0 1 2-2h11a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6z"/><path d="M8 8h7M8 12h7M8 16h4"/></svg>`;
    if (name.includes('খেলা')) return `<svg viewBox="0 0 24 24" ${stroke}><path d="M8 21h8M12 17v4M6 4h12v5a6 6 0 0 1-12 0V4z"/><path d="M6 6H4a2 2 0 0 0 0 4h2M18 6h2a2 2 0 0 1 0 4h-2"/></svg>`;
    if (name.includes('সিনেমা')) return `<svg viewBox="0 0 24 24" ${stroke}><rect x="3" y="5" width="18" height="14" rx="2"/><path d="M7 5v14M17 5v14M3 9.5h4M17 9.5h4M3 14.5h4M17 14.5h4"/></svg>`;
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
  const sourceNameInput = document.getElementById('sourceNameInput');
  const sourceUrlInput = document.getElementById('sourceUrlInput');
  const customSourcesList = document.getElementById('customSourcesList');
  const emptyCustomText = document.getElementById('emptyCustomText');
  const addSourceBtn = document.getElementById('addSourceBtn');
  const closeSourcesBtn = document.getElementById('closeSourcesBtn');

  const playerOverlay = document.getElementById('playerOverlay');
  const playerVideo = document.getElementById('playerVideo');
  const channelBanner = document.getElementById('channelBanner');
  const numberEntry = document.getElementById('numberEntry');
  const playerStatus = document.getElementById('playerStatus');
  const playerNowTitle = document.getElementById('playerNowTitle');
  const btnBack = document.getElementById('btnBack');
  const btnPrevCh = document.getElementById('btnPrevCh');
  const btnNextCh = document.getElementById('btnNextCh');
  const btnPlayPause = document.getElementById('btnPlayPause');
  const btnMute = document.getElementById('btnMute');
  const volumeSlider = document.getElementById('volumeSlider');
  const btnPip = document.getElementById('btnPip');
  const btnFullscreen = document.getElementById('btnFullscreen');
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
  let backupQueue = [];
  let backupsPromise = null;
  let playFailed = false;
  let hls = null;
  let isDirectVideo = false;
  let bannerTimer = null;
  let numberBuffer = '';
  let numberTimer = null;
  let controlsTimer = null;
  let prewarmTimer = null;
  let zapDebounceTimer = null;
  let lastZapAt = 0;
  let playToken = 0;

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

  function streamProxyUrl(url) {
    if (!url || !proxyPort) return url;
    return `http://127.0.0.1:${proxyPort}/stream?url=${encodeURIComponent(url)}`;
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
    const activeTabs = globalMode ? globalTabs : localTabs;
    shellEl.classList.toggle('global-theme', globalMode);
    localModeBtn.classList.toggle('active', !globalMode);
    localModeBtn.setAttribute('aria-pressed', String(!globalMode));
    globeBtn.classList.toggle('active', globalMode);
    globeBtn.setAttribute('aria-pressed', String(globalMode));

    categoryBar.innerHTML = '';
    for (let i = 0; i < activeTabs.length; i++) {
      const category = activeTabs[i];
      if (i === 2) {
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

      if (globalMode) {
        const countSpan = document.createElement('span');
        countSpan.className = 'cat-count hidden';
        btn.appendChild(countSpan);
        btn._countEl = countSpan;
      }

      btn.addEventListener('click', () => selectTab(category, false));
      categoryBar.appendChild(btn);
    }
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
      if (!countEl) continue;
      const n = counts[btn.dataset.category] || 0;
      countEl.textContent = bnDigits(n);
      countEl.classList.remove('hidden');
    }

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
    const scope = query ? GUIDE_ALL : currentTab;
    const reqGlobal = globalMode;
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
    if (playing) return;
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
      const idx = rows.findIndex((r) => r.url === tile.dataset.url);
      if (idx >= 0) openPlayer(idx);
    });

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
    }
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
    if (!playing || playList.length < 2) return;
    const n = playList.length;
    const currentUrl = playList[playIndex] ? playList[playIndex].url : null;
    const urls = [];
    for (const off of [1, -1, 2, -2]) {
      const ch = playList[(playIndex + off + n) % n];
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

  function openPlayer(index, customList = null, isGlobal = globalMode) {
    const sourceList = customList || rows;
    if (!sourceList || sourceList.length === 0) return;
    playList = sourceList.slice();
    playIndex = Math.max(0, Math.min(index, playList.length - 1));
    playIsGlobal = isGlobal;
    lastZapAt = 0;
    playing = true;
    invoke('set_playback_active', { active: true });
    playerOverlay.classList.remove('hidden');
    showControlsTemporarily();
    playCurrent();
  }

  async function closePlayer() {
    if (!playing) return;
    playing = false;
    playToken++;
    clearTimeout(bannerTimer);
    clearTimeout(numberTimer);
    clearTimeout(controlsTimer);
    clearTimeout(zapDebounceTimer);
    clearInterval(prewarmTimer);
    prewarmTimer = null;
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
    await invoke('set_playback_active', { active: false });
    await refreshVisible(false);
  }

  async function detachToPip() {
    if (!playing || playList.length === 0) return;
    const session = {
      channels: playList,
      index: playIndex,
      global: playIsGlobal,
      volume: playerVideo.volume,
      muted: playerVideo.muted,
    };

    // Stop main player playback smoothly and hand off to detached PiP window
    playing = false;
    playToken++;
    clearTimeout(bannerTimer);
    clearTimeout(numberTimer);
    clearTimeout(controlsTimer);
    clearTimeout(zapDebounceTimer);
    clearInterval(prewarmTimer);
    prewarmTimer = null;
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

  function playCurrent() {
    if (!playing || playList.length === 0) return;
    clearTimeout(zapDebounceTimer);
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
    resetPrewarmLoop();
  }

  function startChannelStream(ch, token = ++playToken) {
    playFailed = false;
    currentChannel = ch;
    destroyStream(false);

    const displayTitle = parseChannelDisplay(ch.title).clean;
    playerNowTitle.textContent = `${bnDigits(playIndex + 1)}.  ${displayTitle}`;
    showBanner(`${bnDigits(playIndex + 1)}.  ${displayTitle}`);
    showPlayerStatus(`${displayTitle} চালু হচ্ছে…`);

    const proxied = streamProxyUrl(ch.url);
    const isHlsCandidate = /\.m3u8?(\?|$)/i.test(ch.url) || !/\.(mp4|webm|mkv)(\?|$)/i.test(ch.url);

    if (isHlsCandidate && window.Hls && window.Hls.isSupported()) {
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

      hls.on(window.Hls.Events.ERROR, (_ev, data) => {
        if (token !== playToken || !playing) return;
        if (data.fatal) {
          if (data.type === window.Hls.ErrorTypes.MEDIA_ERROR) {
            hls.recoverMediaError();
          } else if (data.details === window.Hls.ErrorDetails.MANIFEST_PARSING_ERROR) {
            if (hls) {
              hls.destroy();
              hls = null;
            }
            playDirectVideo(proxied, token);
          } else {
            handleStreamUnavailable(token);
          }
        }
      });

      hls.loadSource(proxied);
      hls.attachMedia(playerVideo);
      hls.on(window.Hls.Events.MANIFEST_PARSED, () => {
        if (token !== playToken) return;
        playerVideo.play().catch(() => {});
      });
      hls.on(window.Hls.Events.FRAG_BUFFERED, () => {
        if (startedOnce || token !== playToken || !playing) return;
        startedOnce = true;
        if (playerVideo.paused) {
          playerVideo.play().catch(() => {});
        }
      });
    } else {
      playDirectVideo(proxied, token);
    }
  }

  function playDirectVideo(url, token) {
    if (token !== playToken) return;
    isDirectVideo = true;
    playerVideo.src = url;
    playerVideo.play().catch(() => {});
  }

  playerVideo.addEventListener('playing', () => {
    if (!playing || !currentChannel) return;
    hidePlayerStatus();
    btnPlayPause.textContent = '❚❚';
    invoke('playback_success', { url: currentChannel.url, global: playIsGlobal });
  });

  playerVideo.addEventListener('waiting', () => {
    if (!playing || playFailed) return;
    showPlayerStatus('অপেক্ষা করুন…');
  });

  playerVideo.addEventListener('pause', () => {
    btnPlayPause.textContent = '▶';
  });

  playerVideo.addEventListener('error', () => {
    if (!playing || hls) return;
    handleStreamUnavailable(playToken);
  });

  async function handleStreamUnavailable(token) {
    if (token !== playToken || !playing) return;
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
    showPlayerStatus(`${targetTitle} চালু হচ্ছে…`);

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
    bannerTimer = setTimeout(() => channelBanner.classList.add('hidden'), 3000);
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
      playerOverlay.classList.remove('show-controls');
      if (playing) setCursorHidden(true);
    }, 3000);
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
  btnBack.addEventListener('click', closePlayer);
  btnPrevCh.addEventListener('click', prevChannel);
  btnNextCh.addEventListener('click', nextChannel);
  btnPlayPause.addEventListener('click', () => {
    if (playerVideo.paused) playerVideo.play().catch(() => {});
    else playerVideo.pause();
  });
  btnMute.addEventListener('click', () => {
    playerVideo.muted = !playerVideo.muted;
    btnMute.textContent = playerVideo.muted ? '🔇' : '🔊';
  });
  volumeSlider.addEventListener('input', () => {
    const v = Number(volumeSlider.value) / 100;
    playerVideo.volume = v;
    playerVideo.muted = v === 0;
    btnMute.textContent = playerVideo.muted ? '🔇' : '🔊';
  });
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
    if (optionsDialog.open || sourcesDialog.open) return;

    if (playing) {
      showControlsTemporarily();
      if (e.key === 'Escape' || e.key === 'Backspace') {
        e.preventDefault();
        try {
          const win = getCurrentWindow();
          if (await win.isFullscreen()) {
            await win.setFullscreen(false);
            return;
          }
        } catch (_) {}
        await closePlayer();
      } else if (e.key === 'ArrowUp' || e.key === 'PageUp' || e.key === '[') {
        e.preventDefault();
        prevChannel();
      } else if (e.key === 'ArrowDown' || e.key === 'PageDown' || e.key === ']') {
        e.preventDefault();
        nextChannel();
      } else if (e.key === 'Enter') {
        e.preventDefault();
        if (playFailed) playCurrent();
        else if (currentChannel) showBanner(`${bnDigits(playIndex + 1)}.  ${currentChannel.title}`);
      } else if (e.key === ' ') {
        e.preventDefault();
        if (playerVideo.paused) playerVideo.play().catch(() => {});
        else playerVideo.pause();
      } else if (e.key === 'm' || e.key === 'M') {
        e.preventDefault();
        playerVideo.muted = !playerVideo.muted;
        btnMute.textContent = playerVideo.muted ? '🔇' : '🔊';
      } else if (e.key === 'ArrowLeft') {
        e.preventDefault();
        const nv = Math.max(0, Math.round(playerVideo.volume * 100) - 5);
        volumeSlider.value = String(nv);
        playerVideo.volume = nv / 100;
        playerVideo.muted = nv === 0;
        btnMute.textContent = playerVideo.muted ? '🔇' : '🔊';
      } else if (e.key === 'ArrowRight') {
        e.preventDefault();
        const nv = Math.min(100, Math.round(playerVideo.volume * 100) + 5);
        volumeSlider.value = String(nv);
        playerVideo.volume = nv / 100;
        playerVideo.muted = false;
        btnMute.textContent = '🔊';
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

    await listen('pip-restore', (event) => {
      const s = event.payload;
      if (!s || !s.channels || s.channels.length === 0) return;
      playerVideo.volume = typeof s.volume === 'number' ? s.volume : 1;
      playerVideo.muted = !!s.muted;
      volumeSlider.value = String(Math.round(playerVideo.volume * 100));
      btnMute.textContent = playerVideo.muted ? '🔇' : '🔊';
      openPlayer(s.index, s.channels, !!s.global);
    });

    await listen('pip-closed', () => {
      if (!playing) scheduleRefresh();
    });

    setInterval(() => {
      if (!playing) refreshStatusOnly();
    }, 1500);
  }

  init().catch((err) => {
    console.error('Tarango init failed:', err);
    statusEl.textContent = 'অ্যাপ চালু করতে সমস্যা হয়েছে।';
    statusEl.classList.remove('hidden');
  });
})();
