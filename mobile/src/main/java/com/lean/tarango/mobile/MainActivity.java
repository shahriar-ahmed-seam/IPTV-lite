package com.lean.tarango.mobile;

import android.app.Dialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.lean.tarango.mobile.core.Channel;
import com.lean.tarango.mobile.core.ChannelRepository;
import com.lean.tarango.mobile.core.CustomSources;
import com.lean.tarango.mobile.core.Favorites;
import com.lean.tarango.mobile.core.Guide;
import com.lean.tarango.mobile.core.RecentHistory;
import com.lean.tarango.mobile.core.TarangoApp;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Main Tarango Phone Hub:
 *  - Dark-glass iOS / Apple TV inspired layout
 *  - Independent Local (Teal) & Global (Azure) modes with separate live checking log bars
 *  - Horizontal category chips with live Bangla counts (no ugly scrollbars)
 *  - Global 8-region strip + searchable Country Picker modal
 *  - Continue Watching pill, Recently Watched tab, Custom M3U manager, Recovery mode, Multi-View
 */
public final class MainActivity extends AppCompatActivity implements ChannelRepository.Listener {

    private TarangoApp app;
    private ChannelRepository localRepo;
    private ChannelRepository globalRepo;
    private Favorites favorites;
    private RecentHistory recentHistory;

    private boolean isGlobal = false;
    private boolean recoveryMode = false;
    private String selectedLocalTab = Guide.ALL;
    private String selectedGlobalTab = Guide.ALL;
    private String selectedRegion = "";
    private String selectedCountry = "";
    private String searchQuery = "";

    private List<ChannelRepository.CountryFacet> latestCountries = Collections.emptyList();

    // Header & Filter Views
    private TextView btnModeLocal;
    private LinearLayout btnModeGlobal;
    private ImageView icModeGlobal;
    private TextView tvModeGlobal;
    private EditText searchInput;
    private ImageButton btnClearSearch;
    private LinearLayout btnContinueWatching;
    private View continueDot;
    private TextView tvContinueTitle;
    private View logDot;
    private TextView logModeBadge;
    private TextView tvLogLine;
    private View recoveryBanner;
    private View globalGeoBar;
    private TextView btnCountryPicker;
    private View emptyState;
    private ProgressBar emptySpinner;
    private TextView tvEmptyTitle;
    private TextView tvEmptySubtitle;

    private RecyclerView categoryRecycler;
    private RecyclerView regionRecycler;
    private RecyclerView channelGrid;
    private GridLayoutManager gridLayoutManager;

    private ChannelAdapter channelAdapter;
    private ChipAdapter categoryAdapter;
    private ChipAdapter regionAdapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        app = TarangoApp.get();
        localRepo = app.getLocalRepo();
        globalRepo = app.getGlobalRepo();
        favorites = app.getFavorites();
        recentHistory = app.getRecentHistory();

        bindViews();
        setupAdapters();
        setupListeners();

        localRepo.addListener(this);
        globalRepo.addListener(this);
        localRepo.setActiveMode(true);
        globalRepo.setActiveMode(false);

        refreshAllUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        app.setPlaybackActive(false);
        refreshAllUi();
    }

    @Override
    protected void onPause() {
        super.onPause();
        localRepo.flushNow();
        globalRepo.flushNow();
    }

    @Override
    protected void onDestroy() {
        localRepo.removeListener(this);
        globalRepo.removeListener(this);
        super.onDestroy();
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (gridLayoutManager != null) {
            gridLayoutManager.setSpanCount(computeSpanCount());
        }
    }

    @Override
    public void onRepositoryChanged() {
        refreshAllUi();
    }

    private void bindViews() {
        btnModeLocal = findViewById(R.id.btnModeLocal);
        btnModeGlobal = findViewById(R.id.btnModeGlobal);
        icModeGlobal = findViewById(R.id.icModeGlobal);
        tvModeGlobal = findViewById(R.id.tvModeGlobal);
        searchInput = findViewById(R.id.searchInput);
        btnClearSearch = findViewById(R.id.btnClearSearch);
        btnContinueWatching = findViewById(R.id.btnContinueWatching);
        continueDot = findViewById(R.id.continueDot);
        tvContinueTitle = findViewById(R.id.tvContinueTitle);
        logDot = findViewById(R.id.logDot);
        logModeBadge = findViewById(R.id.logModeBadge);
        tvLogLine = findViewById(R.id.tvLogLine);
        recoveryBanner = findViewById(R.id.recoveryBanner);
        globalGeoBar = findViewById(R.id.globalGeoBar);
        btnCountryPicker = findViewById(R.id.btnCountryPicker);
        emptyState = findViewById(R.id.emptyState);
        emptySpinner = findViewById(R.id.emptySpinner);
        tvEmptyTitle = findViewById(R.id.tvEmptyTitle);
        tvEmptySubtitle = findViewById(R.id.tvEmptySubtitle);
        categoryRecycler = findViewById(R.id.categoryRecycler);
        regionRecycler = findViewById(R.id.regionRecycler);
        channelGrid = findViewById(R.id.channelGrid);
    }

    private void setupAdapters() {
        gridLayoutManager = new GridLayoutManager(this, computeSpanCount());
        channelGrid.setLayoutManager(gridLayoutManager);
        channelGrid.setItemAnimator(null); // Prevents flicker on rapid incremental discoveries

        channelAdapter = new ChannelAdapter(app.getLogoCache(), favorites, new ChannelAdapter.Callbacks() {
            @Override
            public void onChannelClicked(Channel channel, int position) {
                openPlayer(channelAdapter.getItems(), position);
            }

            @Override
            public void onFavoriteToggled(Channel channel, int position) {
                boolean added = favorites.toggle(channel);
                Toast.makeText(
                    MainActivity.this,
                    added ? "পছন্দের তালিকায় যোগ হয়েছে ★" : "পছন্দের তালিকা থেকে সরানো হয়েছে",
                    Toast.LENGTH_SHORT
                ).show();
                refreshAllUi();
            }
        });
        channelGrid.setAdapter(channelAdapter);

        categoryRecycler.setLayoutManager(new LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false));
        categoryAdapter = new ChipAdapter(item -> {
            if (isGlobal) {
                selectedGlobalTab = item.id;
            } else {
                selectedLocalTab = item.id;
            }
            activeRepo().prioritize(item.id);
            refreshAllUi();
            channelGrid.scrollToPosition(0);
        });
        categoryRecycler.setAdapter(categoryAdapter);

        regionRecycler.setLayoutManager(new LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false));
        regionAdapter = new ChipAdapter(item -> {
            selectedRegion = item.id;
            selectedCountry = "";
            refreshAllUi();
            channelGrid.scrollToPosition(0);
        });
        regionRecycler.setAdapter(regionAdapter);
    }

    private void setupListeners() {
        btnModeLocal.setOnClickListener(v -> switchMode(false));
        btnModeGlobal.setOnClickListener(v -> switchMode(true));

        findViewById(R.id.btnMultiView).setOnClickListener(v -> openMultiView());
        findViewById(R.id.btnMore).setOnClickListener(this::showMoreMenu);
        findViewById(R.id.btnExitRecovery).setOnClickListener(v -> {
            recoveryMode = false;
            refreshAllUi();
        });

        btnCountryPicker.setOnClickListener(v -> showCountryPickerDialog());

        btnContinueWatching.setOnClickListener(v -> {
            RecentHistory.Entry latest = recentHistory.latestForMode(isGlobal);
            if (latest == null) return;
            List<Channel> current = channelAdapter.getItems();
            int idx = -1;
            for (int i = 0; i < current.size(); i++) {
                if (current.get(i).url.equals(latest.channel.url)) {
                    idx = i;
                    break;
                }
            }
            if (idx >= 0) {
                openPlayer(current, idx);
            } else {
                List<Channel> single = new ArrayList<>();
                single.add(latest.channel);
                single.addAll(current);
                openPlayer(single, 0);
            }
        });

        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void afterTextChanged(Editable s) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                searchQuery = s != null ? s.toString() : "";
                btnClearSearch.setVisibility(searchQuery.isEmpty() ? View.GONE : View.VISIBLE);
                refreshAllUi();
            }
        });

        btnClearSearch.setOnClickListener(v -> {
            searchInput.setText("");
            searchInput.clearFocus();
        });
    }

    private void switchMode(boolean targetGlobal) {
        if (isGlobal == targetGlobal) return;
        isGlobal = targetGlobal;
        recoveryMode = false;
        localRepo.setActiveMode(!isGlobal);
        globalRepo.setActiveMode(isGlobal);
        channelAdapter.setGlobalMode(isGlobal);
        searchInput.setHint(isGlobal ? R.string.search_hint_global : R.string.search_hint_local);
        refreshAllUi();
        channelGrid.scrollToPosition(0);
    }

    private ChannelRepository activeRepo() {
        return isGlobal ? globalRepo : localRepo;
    }

    private String activeTab() {
        return isGlobal ? selectedGlobalTab : selectedLocalTab;
    }

    private void refreshAllUi() {
        updateModeHeaderStyle();
        updateContinuePill();
        updateLogBar();

        recoveryBanner.setVisibility(recoveryMode ? View.VISIBLE : View.GONE);
        globalGeoBar.setVisibility(isGlobal ? View.VISIBLE : View.GONE);

        ChannelRepository repo = activeRepo();
        String tab = activeTab();

        if (isGlobal) {
            ChannelRepository.GlobalFacets facets =
                repo.globalFacets(selectedRegion, selectedCountry, searchQuery, recoveryMode);
            latestCountries = facets.countries;

            List<ChipItem> catChips = new ArrayList<>();
            for (String t : Guide.GLOBAL_TABS) {
                int cnt = facets.categoryCounts.containsKey(t) ? facets.categoryCounts.get(t) : 0;
                if (cnt > 0 || Guide.ALL.equals(t) || Guide.FAV.equals(t) || Guide.ANIME.equals(t) || t.equals(tab)) {
                    catChips.add(new ChipItem(t, t, cnt, t.equals(tab), true));
                }
            }
            categoryAdapter.submit(catChips);

            List<ChipItem> regChips = new ArrayList<>();
            for (ChannelRepository.RegionFacet rf : facets.regions) {
                boolean active = selectedCountry.isEmpty() && rf.id.equals(selectedRegion);
                regChips.add(new ChipItem(rf.id, rf.label, rf.count, active, true));
            }
            regionAdapter.submit(regChips);

            if (selectedCountry.isEmpty()) {
                btnCountryPicker.setText("🌐 সব দেশ (" + Guide.digits(facets.countries.size()) + ") ▾");
                btnCountryPicker.setBackgroundResource(R.drawable.bg_pill_dark);
                btnCountryPicker.setTextColor(ContextCompat.getColor(this, R.color.text_primary));
            } else {
                btnCountryPicker.setText(Guide.countryDisplayLabel(selectedCountry) + " ×");
                btnCountryPicker.setBackgroundResource(R.drawable.bg_pill_global_active);
                btnCountryPicker.setTextColor(ContextCompat.getColor(this, R.color.accent_global));
            }
        } else {
            Map<String, Integer> counts = repo.localCategoryCounts(searchQuery, recoveryMode);
            List<ChipItem> catChips = new ArrayList<>();
            for (String t : Guide.LOCAL_TABS) {
                int cnt = counts.containsKey(t) ? counts.get(t) : 0;
                if (cnt > 0 || Guide.ALL.equals(t) || Guide.BANGLA.equals(t) || Guide.FAV.equals(t) || t.equals(tab)) {
                    catChips.add(new ChipItem(t, t, cnt, t.equals(tab), false));
                }
            }
            categoryAdapter.submit(catChips);
        }

        List<Channel> visible = repo.visibleFiltered(
            tab,
            searchQuery,
            recoveryMode,
            isGlobal ? selectedRegion : "",
            isGlobal ? selectedCountry : ""
        );
        channelAdapter.submitList(visible);

        updateEmptyState(visible.isEmpty(), repo.getStatus(), tab);
    }

    private void updateModeHeaderStyle() {
        int localColor = ContextCompat.getColor(this, R.color.accent_local);
        int globalColor = ContextCompat.getColor(this, R.color.accent_global);
        int mutedColor = ContextCompat.getColor(this, R.color.text_secondary);

        if (!isGlobal) {
            btnModeLocal.setBackgroundResource(R.drawable.bg_pill_local_active);
            btnModeLocal.setTextColor(localColor);
            btnModeGlobal.setBackground(null);
            icModeGlobal.setImageTintList(ColorStateList.valueOf(mutedColor));
            tvModeGlobal.setTextColor(mutedColor);
        } else {
            btnModeLocal.setBackground(null);
            btnModeLocal.setTextColor(mutedColor);
            btnModeGlobal.setBackgroundResource(R.drawable.bg_pill_global_active);
            icModeGlobal.setImageTintList(ColorStateList.valueOf(globalColor));
            tvModeGlobal.setTextColor(globalColor);
        }
    }

    private void updateContinuePill() {
        RecentHistory.Entry latest = recentHistory.latestForMode(isGlobal);
        if (latest == null) {
            btnContinueWatching.setVisibility(View.GONE);
            return;
        }
        btnContinueWatching.setVisibility(View.VISIBLE);
        Guide.DisplayInfo di = Guide.parseDisplay(latest.channel.title);
        tvContinueTitle.setText(di.cleanTitle);
        btnContinueWatching.setBackgroundResource(
            isGlobal ? R.drawable.bg_pill_global_active : R.drawable.bg_pill_local_active
        );
        int dotColor = ContextCompat.getColor(this, isGlobal ? R.color.accent_global : R.color.accent_local);
        continueDot.setBackgroundTintList(ColorStateList.valueOf(dotColor));
    }

    private void updateLogBar() {
        ChannelRepository.RepoStatus st = activeRepo().getStatus();
        logModeBadge.setText(isGlobal ? R.string.mode_global : R.string.mode_local);
        logModeBadge.setBackgroundResource(
            isGlobal ? R.drawable.bg_pill_global_active : R.drawable.bg_pill_local_active
        );
        int accent = ContextCompat.getColor(this, isGlobal ? R.color.accent_global : R.color.accent_local);
        logModeBadge.setTextColor(accent);

        int dotColor;
        if (st.offline) {
            dotColor = ContextCompat.getColor(this, R.color.live_red);
        } else if (st.removalsSuspended) {
            dotColor = ContextCompat.getColor(this, R.color.warn_amber);
        } else {
            dotColor = accent;
        }
        logDot.setBackgroundTintList(ColorStateList.valueOf(dotColor));
        tvLogLine.setText(st.logLine);
    }

    private void updateEmptyState(boolean empty, ChannelRepository.RepoStatus st, String tab) {
        if (!empty) {
            emptyState.setVisibility(View.GONE);
            return;
        }
        emptyState.setVisibility(View.VISIBLE);
        if (st.scanning && searchQuery.isEmpty() && !Guide.FAV.equals(tab) && !Guide.RECENT.equals(tab)) {
            emptySpinner.setVisibility(View.VISIBLE);
            tvEmptyTitle.setText(isGlobal ? "বিশ্ব চ্যানেল যাচাই হচ্ছে…" : "সচল চ্যানেল খোঁজা হচ্ছে…");
            tvEmptySubtitle.setText("সচল চ্যানেল পাওয়া মাত্রই এখানে সাথে সাথে দেখানো হবে");
        } else if (Guide.FAV.equals(tab)) {
            emptySpinner.setVisibility(View.GONE);
            tvEmptyTitle.setText("কোনো পছন্দের চ্যানেল নেই");
            tvEmptySubtitle.setText("যেকোনো চ্যানেলের ★ আইকনে ট্যাপ করে পছন্দের তালিকায় যোগ করুন");
        } else if (Guide.RECENT.equals(tab)) {
            emptySpinner.setVisibility(View.GONE);
            tvEmptyTitle.setText("সাম্প্রতিক কোনো চ্যানেল নেই");
            tvEmptySubtitle.setText("আপনি যে চ্যানেলগুলো দেখবেন তা এখানে স্বয়ংক্রিয়ভাবে সংরক্ষিত হবে");
        } else if (!searchQuery.isEmpty()) {
            emptySpinner.setVisibility(View.GONE);
            tvEmptyTitle.setText("কোনো চ্যানেল পাওয়া যায়নি");
            tvEmptySubtitle.setText("অন্য নাম বা দেশের কোড দিয়ে চেষ্টা করুন");
        } else {
            emptySpinner.setVisibility(View.GONE);
            tvEmptyTitle.setText(recoveryMode ? "বিচ্ছিন্ন কোনো চ্যানেল নেই" : "এই বিভাগে কোনো চ্যানেল নেই");
            tvEmptySubtitle.setText(st.offline ? "ইন্টারনেট সংযোগ চালু করে রিফ্রেশ করুন" : "অন্য বিভাগ বা রিফ্রেশ চেষ্টা করুন");
        }
    }

    private void openPlayer(List<Channel> list, int position) {
        if (list == null || list.isEmpty()) return;
        PlaybackSession.set(list, position, isGlobal);
        startActivity(new Intent(this, PlayerActivity.class));
    }

    private void openMultiView() {
        List<Channel> list = channelAdapter.getItems();
        if (list.isEmpty()) {
            Toast.makeText(this, "মাল্টি-ভিউ চালু করতে অন্তত ১টি সচল চ্যানেল প্রয়োজন", Toast.LENGTH_SHORT).show();
            return;
        }
        PlaybackSession.set(list, 0, isGlobal);
        startActivity(new Intent(this, MultiViewActivity.class));
    }

    private void showMoreMenu(View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor, Gravity.END);
        menu.getMenu().add(0, 1, 0, getString(R.string.refresh_now));
        menu.getMenu().add(0, 2, 1, recoveryMode ? getString(R.string.exit_recovery) : getString(R.string.recovery_mode));
        if (!isGlobal) {
            menu.getMenu().add(0, 3, 2, getString(R.string.custom_sources));
        }
        menu.getMenu().add(0, 4, 3, getString(R.string.clear_recents));
        menu.getMenu().add(0, 5, 4, "তরঙ্গ v1.7.1 (Phone)");

        menu.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1:
                    activeRepo().manualRefresh();
                    Toast.makeText(this, "ব্যাকগ্রাউন্ডে নতুন করে যাচাই শুরু হয়েছে", Toast.LENGTH_SHORT).show();
                    return true;
                case 2:
                    recoveryMode = !recoveryMode;
                    refreshAllUi();
                    return true;
                case 3:
                    showCustomSourcesDialog();
                    return true;
                case 4:
                    recentHistory.clear();
                    refreshAllUi();
                    Toast.makeText(this, "সাম্প্রতিক তালিকা মুছে ফেলা হয়েছে", Toast.LENGTH_SHORT).show();
                    return true;
                default:
                    return true;
            }
        });
        menu.show();
    }

    private void showCountryPickerDialog() {
        if (!selectedCountry.isEmpty()) {
            // Tapping an active country pill clears the filter directly for fast mobile ergonomics
            selectedCountry = "";
            refreshAllUi();
            return;
        }

        Dialog dlg = new Dialog(this, R.style.TarangoDialogTheme);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dlg.setContentView(R.layout.dialog_country_picker);
        if (dlg.getWindow() != null) {
            dlg.getWindow().setLayout(
                (int) (getResources().getDisplayMetrics().widthPixels * 0.92f),
                ViewGroup.LayoutParams.WRAP_CONTENT
            );
        }

        EditText etSearch = dlg.findViewById(R.id.etCountrySearch);
        RecyclerView rv = dlg.findViewById(R.id.countryRecycler);
        rv.setLayoutManager(new LinearLayoutManager(this));

        List<ChannelRepository.CountryFacet> allCountries = new ArrayList<>(latestCountries);
        CountryAdapter adapter = new CountryAdapter(allCountries, code -> {
            selectedCountry = code;
            dlg.dismiss();
            refreshAllUi();
            channelGrid.scrollToPosition(0);
        });
        rv.setAdapter(adapter);

        etSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {}

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
                String q = Guide.searchKey(s != null ? s.toString() : "");
                if (q.isEmpty()) {
                    adapter.setItems(allCountries);
                    return;
                }
                List<ChannelRepository.CountryFacet> filtered = new ArrayList<>();
                for (ChannelRepository.CountryFacet cf : allCountries) {
                    Guide.CountryMeta meta = Guide.countryMeta(cf.code);
                    String hay = (cf.code + " " + cf.label + " " + meta.english + " " + meta.bangla)
                        .toLowerCase(Locale.ROOT);
                    if (Guide.searchKey(hay).contains(q)) {
                        filtered.add(cf);
                    }
                }
                adapter.setItems(filtered);
            }
        });

        dlg.findViewById(R.id.btnCloseCountryDialog).setOnClickListener(v -> dlg.dismiss());
        dlg.show();
    }

    private void showCustomSourcesDialog() {
        Dialog dlg = new Dialog(this, R.style.TarangoDialogTheme);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dlg.setContentView(R.layout.dialog_custom_sources);
        if (dlg.getWindow() != null) {
            dlg.getWindow().setLayout(
                (int) (getResources().getDisplayMetrics().widthPixels * 0.92f),
                ViewGroup.LayoutParams.WRAP_CONTENT
            );
        }

        EditText etName = dlg.findViewById(R.id.etSourceName);
        EditText etUrl = dlg.findViewById(R.id.etSourceUrl);
        LinearLayout listBox = dlg.findViewById(R.id.customSourcesList);

        Runnable renderList = new Runnable() {
            @Override
            public void run() {
                listBox.removeAllViews();
                List<CustomSources.Entry> entries = app.getCustomSources().entries();
                if (entries.isEmpty()) {
                    TextView empty = new TextView(MainActivity.this);
                    empty.setText("এখনো কোনো কাস্টম M3U তালিকা যোগ করা হয়নি");
                    empty.setTextColor(ContextCompat.getColor(MainActivity.this, R.color.text_muted));
                    empty.setTextSize(12f);
                    empty.setPadding(6, 10, 6, 10);
                    listBox.addView(empty);
                    return;
                }
                for (CustomSources.Entry e : entries) {
                    LinearLayout row = new LinearLayout(MainActivity.this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setBackgroundResource(R.drawable.bg_log_bar);
                    row.setPadding(24, 16, 16, 16);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    );
                    lp.bottomMargin = 10;
                    row.setLayoutParams(lp);

                    LinearLayout texts = new LinearLayout(MainActivity.this);
                    texts.setOrientation(LinearLayout.VERTICAL);
                    texts.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                    TextView tvN = new TextView(MainActivity.this);
                    tvN.setText(e.name);
                    tvN.setTextColor(ContextCompat.getColor(MainActivity.this, R.color.text_primary));
                    tvN.setTextSize(13f);

                    TextView tvU = new TextView(MainActivity.this);
                    tvU.setText(e.url);
                    tvU.setTextColor(ContextCompat.getColor(MainActivity.this, R.color.text_muted));
                    tvU.setTextSize(10f);
                    tvU.setMaxLines(1);

                    texts.addView(tvN);
                    texts.addView(tvU);
                    row.addView(texts);

                    TextView del = new TextView(MainActivity.this);
                    del.setText("মুছুন");
                    del.setTextColor(ContextCompat.getColor(MainActivity.this, R.color.live_red));
                    del.setTextSize(12f);
                    del.setPadding(16, 8, 8, 8);
                    del.setOnClickListener(v -> {
                        localRepo.removeCustomSource(e.url);
                        run();
                    });
                    row.addView(del);
                    listBox.addView(row);
                }
            }
        };
        renderList.run();

        dlg.findViewById(R.id.btnAddSource).setOnClickListener(v -> {
            String n = etName.getText().toString().trim();
            String u = etUrl.getText().toString().trim();
            if (localRepo.addCustomSource(n, u)) {
                etName.setText("");
                etUrl.setText("");
                renderList.run();
                Toast.makeText(this, "নতুন প্লেলিস্ট যোগ ও যাচাই শুরু হয়েছে", Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "সঠিক http/https M3U লিংক দিন", Toast.LENGTH_SHORT).show();
            }
        });

        dlg.findViewById(R.id.btnCloseSourcesDialog).setOnClickListener(v -> dlg.dismiss());
        dlg.show();
    }

    private int computeSpanCount() {
        int widthDp = getResources().getConfiguration().screenWidthDp;
        if (widthDp >= 900) return 5;
        if (widthDp >= 640) return 4;
        if (widthDp >= 480) return 3;
        return 2;
    }

    // ---------- Lightweight Chip & Country Adapters ----------

    private static final class ChipItem {
        final String id;
        final String label;
        final int count;
        final boolean selected;
        final boolean globalStyle;

        ChipItem(String id, String label, int count, boolean selected, boolean globalStyle) {
            this.id = id;
            this.label = label;
            this.count = count;
            this.selected = selected;
            this.globalStyle = globalStyle;
        }
    }

    private interface OnChipClick {
        void onClick(ChipItem item);
    }

    private static final class ChipAdapter extends RecyclerView.Adapter<ChipAdapter.VH> {
        private final List<ChipItem> items = new ArrayList<>();
        private final OnChipClick listener;

        ChipAdapter(OnChipClick listener) {
            this.listener = listener;
        }

        void submit(List<ChipItem> next) {
            items.clear();
            items.addAll(next);
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_chip, parent, false);
            return new VH(v);
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int position) {
            ChipItem it = items.get(position);
            h.tvLabel.setText(it.label);
            h.tvCount.setText(Guide.digits(it.count));
            if (it.selected) {
                h.root.setBackgroundResource(
                    it.globalStyle ? R.drawable.bg_pill_global_active : R.drawable.bg_pill_local_active
                );
                int accent = ContextCompat.getColor(
                    h.itemView.getContext(),
                    it.globalStyle ? R.color.accent_global : R.color.accent_local
                );
                h.tvLabel.setTextColor(accent);
                h.tvCount.setTextColor(accent);
            } else {
                h.root.setBackgroundResource(R.drawable.bg_pill_dark);
                h.tvLabel.setTextColor(ContextCompat.getColor(h.itemView.getContext(), R.color.text_secondary));
                h.tvCount.setTextColor(ContextCompat.getColor(h.itemView.getContext(), R.color.text_muted));
            }
            h.root.setOnClickListener(v -> listener.onClick(it));
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        static final class VH extends RecyclerView.ViewHolder {
            final View root;
            final TextView tvLabel;
            final TextView tvCount;

            VH(View v) {
                super(v);
                root = v.findViewById(R.id.chipRoot);
                tvLabel = v.findViewById(R.id.tvChipLabel);
                tvCount = v.findViewById(R.id.tvChipCount);
            }
        }
    }

    private interface OnCountryClick {
        void onPick(String code);
    }

    private static final class CountryAdapter extends RecyclerView.Adapter<CountryAdapter.VH> {
        private List<ChannelRepository.CountryFacet> items;
        private final OnCountryClick onClick;

        CountryAdapter(List<ChannelRepository.CountryFacet> items, OnCountryClick onClick) {
            this.items = new ArrayList<>(items);
            this.onClick = onClick;
        }

        void setItems(List<ChannelRepository.CountryFacet> next) {
            this.items = new ArrayList<>(next);
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_country_row, parent, false);
            return new VH(v);
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int position) {
            ChannelRepository.CountryFacet cf = items.get(position);
            h.tvName.setText(cf.label);
            h.tvCount.setText(Guide.digits(cf.count));
            h.itemView.setOnClickListener(v -> onClick.onPick(cf.code));
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        static final class VH extends RecyclerView.ViewHolder {
            final TextView tvName;
            final TextView tvCount;

            VH(View v) {
                super(v);
                tvName = v.findViewById(R.id.tvCountryName);
                tvCount = v.findViewById(R.id.tvCountryCount);
            }
        }
    }
}
