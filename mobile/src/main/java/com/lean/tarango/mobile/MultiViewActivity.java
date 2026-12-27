package com.lean.tarango.mobile;

import android.content.Intent;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.OptIn;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.PlayerView;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.lean.tarango.mobile.core.Channel;
import com.lean.tarango.mobile.core.Guide;
import com.lean.tarango.mobile.core.LocalStreamProxy;
import com.lean.tarango.mobile.core.TarangoApp;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Simultaneous 2-Screen & 4-Screen Live Multi-View Split Screen:
 *  - Tap any tile to focus audio (other tiles stay silently live!)
 *  - Double-tap any tile to expand it fullscreen into PlayerActivity
 *  - Swap any slot's channel via the slide-over picker drawer
 *  - Automatic orientation adaptation (stacked in portrait, side-by-side in landscape)
 */
@OptIn(markerClass = UnstableApi.class)
public final class MultiViewActivity extends AppCompatActivity {

    private static final int MAX_SLOTS = 4;

    private TarangoApp app;
    private LocalStreamProxy proxy;
    private List<Channel> channels = Collections.emptyList();
    private boolean isGlobal = false;

    private int activeCount = 2; // 2 or 4
    private int focusedSlot = 0;

    private final ExoPlayer[] players = new ExoPlayer[MAX_SLOTS];
    private final int[] slotChannelIndex = new int[MAX_SLOTS];
    private final boolean[] slotTriedProgressive = new boolean[MAX_SLOTS];
    private final int[] slotRetries = new int[MAX_SLOTS];
    private final FrameLayout[] slotContainers = new FrameLayout[MAX_SLOTS];
    private final View[] slotBorders = new View[MAX_SLOTS];
    private final TextView[] slotLabels = new TextView[MAX_SLOTS];
    private final long[] lastTapAt = new long[MAX_SLOTS];

    private LinearLayout multiGridContainer;
    private TextView btnLayout2;
    private TextView btnLayout4;
    private View slotPickerBackdrop;
    private TextView tvSlotPickerTitle;
    private EditText slotSearchInput;
    private RecyclerView slotPickerRecycler;
    private SlotChannelAdapter pickerAdapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_multiview);

        app = TarangoApp.get();
        proxy = app.getProxy();
        channels = PlaybackSession.getList();
        isGlobal = PlaybackSession.isGlobal();
        int startIdx = PlaybackSession.getIndex();

        if (channels.isEmpty()) {
            finish();
            return;
        }

        for (int i = 0; i < MAX_SLOTS; i++) {
            slotChannelIndex[i] = (startIdx + i) % channels.size();
        }

        bindViews();
        setupToolbarAndPicker();
        enterImmersive();
        app.setPlaybackActive(true);

        buildGrid();
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        buildGrid();
    }

    @Override
    protected void onDestroy() {
        releaseAllPlayers();
        app.setPlaybackActive(false);
        super.onDestroy();
    }

    private void bindViews() {
        multiGridContainer = findViewById(R.id.multiGridContainer);
        btnLayout2 = findViewById(R.id.btnLayout2);
        btnLayout4 = findViewById(R.id.btnLayout4);
        slotPickerBackdrop = findViewById(R.id.slotPickerBackdrop);
        tvSlotPickerTitle = findViewById(R.id.tvSlotPickerTitle);
        slotSearchInput = findViewById(R.id.slotSearchInput);
        slotPickerRecycler = findViewById(R.id.slotPickerRecycler);
    }

    private void setupToolbarAndPicker() {
        btnLayout2.setOnClickListener(v -> switchLayoutCount(2));
        btnLayout4.setOnClickListener(v -> switchLayoutCount(4));
        findViewById(R.id.btnPickSlotChannel).setOnClickListener(v -> openSlotPicker());
        findViewById(R.id.btnMultiClose).setOnClickListener(v -> finish());
        findViewById(R.id.btnCloseSlotPicker).setOnClickListener(v -> slotPickerBackdrop.setVisibility(View.GONE));
        slotPickerBackdrop.setOnClickListener(v -> slotPickerBackdrop.setVisibility(View.GONE));

        slotPickerRecycler.setLayoutManager(new LinearLayoutManager(this));
        pickerAdapter = new SlotChannelAdapter(channels, originalIdx -> {
            slotChannelIndex[focusedSlot] = originalIdx;
            loadSlotChannel(focusedSlot, false);
            slotPickerBackdrop.setVisibility(View.GONE);
        });
        slotPickerRecycler.setAdapter(pickerAdapter);

        slotSearchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {}

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
                pickerAdapter.filter(s != null ? s.toString() : "");
            }
        });
    }

    private void switchLayoutCount(int count) {
        if (activeCount == count) return;
        activeCount = count;
        if (focusedSlot >= activeCount) focusedSlot = 0;
        updateLayoutButtons();
        buildGrid();
    }

    private void updateLayoutButtons() {
        int activeColor = ContextCompat.getColor(this, R.color.accent_local);
        int mutedColor = ContextCompat.getColor(this, R.color.text_secondary);
        if (activeCount == 2) {
            btnLayout2.setBackgroundResource(R.drawable.bg_pill_local_active);
            btnLayout2.setTextColor(activeColor);
            btnLayout4.setBackground(null);
            btnLayout4.setTextColor(mutedColor);
        } else {
            btnLayout4.setBackgroundResource(R.drawable.bg_pill_local_active);
            btnLayout4.setTextColor(activeColor);
            btnLayout2.setBackground(null);
            btnLayout2.setTextColor(mutedColor);
        }
    }

    private void buildGrid() {
        releaseUnusedPlayers();
        multiGridContainer.removeAllViews();

        boolean landscape = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;

        if (activeCount == 2) {
            multiGridContainer.setOrientation(landscape ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
            for (int i = 0; i < 2; i++) {
                FrameLayout tile = createOrReuseTile(i);
                LinearLayout.LayoutParams lp = landscape
                    ? new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                    : new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
                tile.setLayoutParams(lp);
                multiGridContainer.addView(tile);
            }
        } else {
            multiGridContainer.setOrientation(LinearLayout.VERTICAL);
            for (int row = 0; row < 2; row++) {
                LinearLayout rowBox = new LinearLayout(this);
                rowBox.setOrientation(LinearLayout.HORIZONTAL);
                rowBox.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
                ));
                for (int col = 0; col < 2; col++) {
                    int idx = row * 2 + col;
                    FrameLayout tile = createOrReuseTile(idx);
                    tile.setLayoutParams(new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.MATCH_PARENT, 1f
                    ));
                    rowBox.addView(tile);
                }
                multiGridContainer.addView(rowBox);
            }
        }

        updateAudioFocus();
    }

    private FrameLayout createOrReuseTile(final int slot) {
        if (slotContainers[slot] != null) {
            ViewGroup parent = (ViewGroup) slotContainers[slot].getParent();
            if (parent != null) parent.removeView(slotContainers[slot]);
            return slotContainers[slot];
        }

        FrameLayout box = new FrameLayout(this);
        box.setBackgroundColor(0xFF000000);

        PlayerView pv = new PlayerView(this);
        pv.setUseController(false);
        pv.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT);
        pv.setLayoutParams(new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ));
        box.addView(pv);

        View border = new View(this);
        border.setLayoutParams(new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ));
        box.addView(border);

        TextView label = new TextView(this);
        FrameLayout.LayoutParams llp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.START
        );
        llp.setMargins(18, 0, 18, 18);
        label.setLayoutParams(llp);
        label.setBackgroundResource(R.drawable.bg_player_pill);
        label.setTextColor(ContextCompat.getColor(this, R.color.text_primary));
        label.setTextSize(11f);
        label.setPadding(24, 10, 24, 10);
        label.setMaxLines(1);
        box.addView(label);

        box.setOnClickListener(v -> {
            long now = System.currentTimeMillis();
            if (now - lastTapAt[slot] < 320L) {
                // Double-tap -> expand this slot into fullscreen PlayerActivity!
                PlaybackSession.set(channels, slotChannelIndex[slot], isGlobal);
                startActivity(new Intent(this, PlayerActivity.class));
                finish();
                return;
            }
            lastTapAt[slot] = now;
            focusedSlot = slot;
            updateAudioFocus();
        });

        slotContainers[slot] = box;
        slotBorders[slot] = border;
        slotLabels[slot] = label;

        DefaultLoadControl lc = new DefaultLoadControl.Builder()
            .setBufferDurationsMs(10_000, 30_000, 1_200, 2_000)
            .build();
        ExoPlayer exo = new ExoPlayer.Builder(this).setLoadControl(lc).build();
        exo.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_READY) {
                    slotRetries[slot] = 0;
                } else if (state == Player.STATE_ENDED) {
                    loadSlotChannel(slot, true);
                }
            }

            @Override
            public void onPlayerError(@NonNull PlaybackException error) {
                if (!slotTriedProgressive[slot]) {
                    slotTriedProgressive[slot] = true;
                    loadSlotChannelWithMime(slot, false, null);
                } else if (slotRetries[slot] < 2) {
                    slotRetries[slot]++;
                    loadSlotChannel(slot, true);
                }
            }
        });
        players[slot] = exo;
        pv.setPlayer(exo);
        loadSlotChannel(slot, false);
        return box;
    }

    private void loadSlotChannel(int slot, boolean fresh) {
        if (channels.isEmpty()) return;
        slotTriedProgressive[slot] = false;
        Channel ch = channels.get(slotChannelIndex[slot]);
        loadSlotChannelWithMime(slot, fresh, LocalStreamProxy.initialMimeHint(ch.url));
    }

    private void loadSlotChannelWithMime(int slot, boolean fresh, String mimeHint) {
        ExoPlayer exo = players[slot];
        if (exo == null || channels.isEmpty()) return;
        Channel ch = channels.get(slotChannelIndex[slot]);
        String url = proxy.buildStreamUrl(ch.url, fresh);
        MediaItem.Builder mb = new MediaItem.Builder().setUri(Uri.parse(url));
        if (mimeHint != null) mb.setMimeType(mimeHint);
        exo.setMediaItem(mb.build());
        exo.prepare();
        exo.setPlayWhenReady(true);
        updateAudioFocus();
    }

    private void updateAudioFocus() {
        for (int i = 0; i < activeCount; i++) {
            boolean focused = (i == focusedSlot);
            if (players[i] != null) {
                players[i].setVolume(focused ? 1.0f : 0.0f);
            }
            if (slotBorders[i] != null) {
                slotBorders[i].setBackgroundResource(
                    focused ? R.drawable.bg_multiview_active : R.drawable.bg_multiview_idle
                );
            }
            if (slotLabels[i] != null && !channels.isEmpty()) {
                Channel ch = channels.get(slotChannelIndex[i]);
                String icon = focused ? "🔊 " : "🔇 ";
                slotLabels[i].setText(icon + Guide.digits(i + 1) + ". " + Guide.parseDisplay(ch.title).cleanTitle);
            }
        }
    }

    private void openSlotPicker() {
        tvSlotPickerTitle.setText("স্ক্রিন " + Guide.digits(focusedSlot + 1) + " — চ্যানেল বাছুন");
        slotSearchInput.setText("");
        slotPickerBackdrop.setVisibility(View.VISIBLE);
    }

    private void releaseUnusedPlayers() {
        for (int i = activeCount; i < MAX_SLOTS; i++) {
            if (players[i] != null) {
                players[i].release();
                players[i] = null;
            }
            slotContainers[i] = null;
            slotBorders[i] = null;
            slotLabels[i] = null;
        }
    }

    private void releaseAllPlayers() {
        for (int i = 0; i < MAX_SLOTS; i++) {
            if (players[i] != null) {
                players[i].release();
                players[i] = null;
            }
        }
    }

    private void enterImmersive() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController ctrl = getWindow().getInsetsController();
            if (ctrl != null) {
                ctrl.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                ctrl.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            );
        }
    }

    private interface OnSlotPick {
        void onPick(int originalIdx);
    }

    private static final class Entry {
        final Channel ch;
        final int idx;

        Entry(Channel ch, int idx) {
            this.ch = ch;
            this.idx = idx;
        }
    }

    private static final class SlotChannelAdapter extends RecyclerView.Adapter<SlotChannelAdapter.VH> {
        private final List<Entry> all = new ArrayList<>();
        private final List<Entry> shown = new ArrayList<>();
        private final OnSlotPick onPick;

        SlotChannelAdapter(List<Channel> list, OnSlotPick onPick) {
            this.onPick = onPick;
            for (int i = 0; i < list.size(); i++) {
                Entry e = new Entry(list.get(i), i);
                all.add(e);
                shown.add(e);
            }
        }

        void filter(String raw) {
            String q = Guide.searchKey(raw);
            shown.clear();
            if (q.isEmpty()) {
                shown.addAll(all);
            } else {
                for (Entry e : all) {
                    if (e.ch.search.contains(q)) shown.add(e);
                }
            }
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_drawer_channel, parent, false);
            return new VH(v);
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int pos) {
            Entry e = shown.get(pos);
            h.tvIdx.setText(Guide.digits(e.idx + 1));
            h.tvTitle.setText(Guide.parseDisplay(e.ch.title).cleanTitle);
            h.root.setOnClickListener(v -> onPick.onPick(e.idx));
        }

        @Override
        public int getItemCount() {
            return shown.size();
        }

        static final class VH extends RecyclerView.ViewHolder {
            final View root;
            final TextView tvIdx;
            final TextView tvTitle;

            VH(View v) {
                super(v);
                root = v.findViewById(R.id.drawerRowRoot);
                tvIdx = v.findViewById(R.id.tvDrawerIdx);
                tvTitle = v.findViewById(R.id.tvDrawerTitle);
            }
        }
    }
}
