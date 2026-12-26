/* Tarango Desktop (Rust + Tauri v2) — Exact 1:1 Android UI + Global Mode + Detached PiP */
(function () {
  'use strict';

  const invoke = window.__TAURI__.core.invoke;
  const listen = window.__TAURI__.event.listen;
  const getCurrentWindow = window.__TAURI__.window.getCurrentWindow;

  const GUIDE_ALL = 'সব চ্যানেল';
  const GUIDE_FAV = 'পছন্দের';

  const STAR_SVG = '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M12 17.27L18.18 21l-1.64-7.03L22 9.24l-7.19-.61L12 2 9.19 8.63 2 9.24l5.46 4.73L5.82 21z"/></svg>';

  // ---------- DOM refs ----------
  const categoryBar = document.getElementById('categoryBar');
  const summaryEl = document.getElementById('summary');
  const localLogBar = document.getElementById('localLogBar');
  const localLogText = document.getElementById('localLogText');
  const globalLogBar = document.getElementById('globalLogBar');
  const globalLogText = document.getElementById('globalLogText');
  const globalFilterBar = document.getElementById('globalFilterBar');
  const regionPillsEl = document.getElementById('regionPills');
  const countrySelectEl = document.getElementById('countrySelect');
  const searchInput = document.getElementById('searchInput');
  const clearSearchBtn = document.getElementById('clearSearch');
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
    categoryBar.classList.toggle('global-sidebar', globalMode);
    categoryBar.innerHTML = '';
    for (const category of activeTabs) {
      const btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'cat-btn' + (category === currentTab ? ' selected' : '');
      btn.dataset.category = category;
      btn.title = category;

      if (globalMode) {
        const labelSpan = document.createElement('span');
        labelSpan.className = 'cat-label';
        labelSpan.textContent = category;
        const countSpan = document.createElement('span');
        countSpan.className = 'cat-count hidden';
        btn.append(labelSpan, countSpan);
        btn._countEl = countSpan;
      } else {
        btn.textContent = category;
      }

      btn.addEventListener('click', () => selectTab(category, false));
      categoryBar.appendChild(btn);
    }
    categoryBar.scrollTop = 0;
  }

  function renderGlobalFacets(facets) {
    globalFilterBar.classList.toggle('hidden', !globalMode);
    if (!globalMode || !facets) return;

    // 1. Update live per-category counts on Global sidebar
    const counts = facets.category_counts || {};
    for (const btn of categoryBar.children) {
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
        countrySelectEl.value = '';
        await refreshVisible(true);
      });
      regionPillsEl.appendChild(pill);
    }

    // 3. Update Country dropdown only when countries/counts changed
    const countries = facets.countries || [];
    const sig = globalRegion + '|' + countries.map((c) => c.code + ':' + c.count).join(',');
    if (sig !== lastCountriesSig) {
      lastCountriesSig = sig;
      countrySelectEl.innerHTML = '';
      const allOpt = document.createElement('option');
      allOpt.value = '';
      allOpt.textContent = globalRegion ? 'এই অঞ্চলের সব দেশ' : `সব দেশ (${bnDigits(countries.length)}টি)`;
      countrySelectEl.appendChild(allOpt);
      for (const c of countries) {
        const opt = document.createElement('option');
        opt.value = c.code;
        opt.textContent = `${c.label} · ${bnDigits(c.count)}`;
        countrySelectEl.appendChild(opt);
      }
    }
    if (countrySelectEl.value !== globalCountry) {
      countrySelectEl.value = globalCountry;
    }
  }

  countrySelectEl.addEventListener('change', async () => {
    globalCountry = countrySelectEl.value || '';
    await refreshVisible(true);
  });

  function updateSidebarSelection() {
    const activeTab = query ? GUIDE_ALL : currentTab;
    for (const btn of categoryBar.children) {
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
    }
    updateSidebarSelection();
    // Prioritize in background without blocking immediate category render
    invoke('prioritize_tab', { tab: currentTab, global: globalMode }).catch(() => {});
    await refreshVisible(true);
  }

  async function toggleGlobalMode() {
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
      globeBtn.classList.add('active');
      globeBtn.setAttribute('aria-pressed', 'true');
      globeBtn.title = 'আগের চ্যানেলে ফিরুন';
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
      globeBtn.classList.remove('active');
      globeBtn.setAttribute('aria-pressed', 'false');
      globeBtn.title = 'বিশ্ব চ্যানেল (iptv-org)';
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

  globeBtn.addEventListener('click', toggleGlobalMode);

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

    const top = document.createElement('div');
    top.className = 'tile-top';

    const num = document.createElement('span');
    num.className = 'tile-num hidden';

    const ccBadge = document.createElement('span');
    ccBadge.className = 'tile-cc hidden';

    const fallback = document.createElement('span');
    fallback.className = 'tile-fallback';

    const logo = document.createElement('img');
    logo.className = 'tile-logo';
    logo.alt = '';
    logo.decoding = 'async';
    logo.addEventListener('load', () => {
      if (!logo.getAttribute('src')) return;
      fallback.classList.add('hidden');
      num.classList.remove('hidden');
      logo.classList.add('loaded');
    });
    logo.addEventListener('error', () => {
      logo.classList.remove('loaded');
      num.classList.add('hidden');
      fallback.classList.remove('hidden');
    });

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

    top.append(num, ccBadge, fallback, logo, star);

    const name = document.createElement('div');
    name.className = 'tile-name';

    tile.append(top, name);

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

    tile._refs = { num, ccBadge, fallback, logo, star, name, logoUrl: null };
    return tile;
  }

  function updateTileNode(tile, ch, index) {
    const refs = tile._refs;
    const digits = bnDigits(index + 1);
    if (refs.num.textContent !== digits) refs.num.textContent = digits;
    if (refs.fallback.textContent !== digits) refs.fallback.textContent = digits;
    if (refs.name.textContent !== ch.title) refs.name.textContent = ch.title;

    if (globalMode && ch.country) {
      if (refs.ccBadge.textContent !== ch.country) refs.ccBadge.textContent = ch.country;
      refs.ccBadge.classList.remove('hidden');
    } else {
      refs.ccBadge.classList.add('hidden');
    }

    refs.star.classList.toggle('fav', !!ch.favorite);
    tile.classList.toggle('below-fold', index >= 24);

    const wantedLogo = ch.logo || null;
    if (refs.logoUrl !== wantedLogo) {
      refs.logoUrl = wantedLogo;
      if (wantedLogo) {
        refs.logo.classList.remove('loaded');
        refs.num.classList.add('hidden');
        refs.fallback.classList.remove('hidden');
        refs.logo.src = logoProxyUrl(wantedLogo);
      } else {
        refs.logo.removeAttribute('src');
        refs.logo.classList.remove('loaded');
        refs.num.classList.add('hidden');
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
    const label = globalMode ? `বিশ্ব · ${baseLabel}` : baseLabel;
    const suffix = repoStatus.offline
      ? '  ইন্টারনেট নেই'
      : repoStatus.scanning
        ? '  যাচাই চলছে…'
        : '';
    summaryEl.textContent = `${label}  ·  ${bnDigits(rows.length)}টি${suffix}`;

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
    query = val.trim();
    updateSidebarSelection();
    await refreshVisible(true);
  });

  clearSearchBtn.addEventListener('click', async () => {
    searchInput.value = '';
    query = '';
    clearSearchBtn.classList.add('hidden');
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

    playerNowTitle.textContent = `${bnDigits(playIndex + 1)}.  ${ch.title}`;
    showBanner(`${bnDigits(playIndex + 1)}.  ${ch.title}`);
    showPlayerStatus(`${ch.title} চালু হচ্ছে…`);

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
    playerNowTitle.textContent = `${bnDigits(playIndex + 1)}.  ${target.title}`;
    showBanner(`${bnDigits(playIndex + 1)}.  ${target.title}`);
    showPlayerStatus(`${target.title} চালু হচ্ছে…`);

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

    if (document.activeElement === searchInput) {
      if (e.key === 'Escape') {
        e.preventDefault();
        if (searchInput.value) clearSearchBtn.click();
        else searchInput.blur();
      }
      return;
    }

    if (e.key === 'Escape') {
      if (query) {
        e.preventDefault();
        clearSearchBtn.click();
      } else if (globalMode && (globalCountry || globalRegion)) {
        e.preventDefault();
        globalCountry = '';
        globalRegion = '';
        countrySelectEl.value = '';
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
      const cats = Array.from(categoryBar.children);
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
