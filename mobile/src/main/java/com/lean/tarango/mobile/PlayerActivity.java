package com.lean.tarango.mobile;

import android.app.AlertDialog;
import android.app.PendingIntent;
import android.app.PictureInPictureParams;
import android.app.RemoteAction;
import android.content.BroadcastReceiver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.drawable.Icon;
import android.media.AudioManager;
import android.media.audiofx.LoudnessEnhancer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Rational;
import android.view.GestureDetector;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.PixelCopy;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.OptIn;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.BehindLiveWindowException;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.PlayerView;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.lean.tarango.mobile.core.Channel;
import com.lean.tarango.mobile.core.ChannelRepository;
import com.lean.tarango.mobile.core.Favorites;
import com.lean.tarango.mobile.core.Guide;
import com.lean.tarango.mobile.core.LocalStreamProxy;
import com.lean.tarango.mobile.core.StreamRecorder;
import com.lean.tarango.mobile.core.TarangoApp;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Full-featured touch IPTV player for Android phones:
 *  - Media3 ExoPlayer via LocalStreamProxy (seamless session renewal, headers, cookies, pre-warm)
 *  - 1.5s auto-hiding dark-glass controls with Favorite Star (★) toggle
 *  - Native Android Picture-in-Picture (PiP) with Prev / Play-Pause / Next remote actions
 *  - Gestures: Left drag = Brightness, Right drag = Volume + 200% Audio Boost, Double-tap = -10s / LIVE / Play-Pause
 *  - Live Timeshift (-10s & LIVE), Last-Channel Flip, Slide-Over Quick Channel Drawer
 *  - Settings: Dynamic Quality Picker, Aspect Ratio, Sleep Timer, Audio Boost, Live Stats HUD
 *  - Screen Lock, Zero-CPU Live .ts Recording, PNG Frame Snapshot, Orientation Toggle
 *  - Bulletproof silent auto-reconnect & verified backup mirror failover
 */
@OptIn(markerClass = UnstableApi.class)
public final class PlayerActivity extends AppCompatActivity {

    private static final long AUTO_HIDE_DELAY_MS = 1500L;
    private static final long STALL_TIMEOUT_MS = 18_000L;
    private static final String PREFS_NAME = "tarango_player_prefs";
    private static final String KEY_SMOOTH_BUFFER = "smooth_buffer_mode";
    private static final long SMOOTH_TARGET_OFFSET_MS = 20_000L;
    private static final long LIVE_TARGET_OFFSET_MS = 4_000L;
    private static final String ACTION_PIP_CTRL = "com.lean.tarango.mobile.PIP_CTRL";
    private static final String EXTRA_PIP_CMD = "cmd";
    private static final int PIP_PREV = 1;
    private static final int PIP_TOGGLE = 2;
    private static final int PIP_NEXT = 3;

    private TarangoApp app;
    private LocalStreamProxy proxy;
    private Favorites favorites;
    private ChannelRepository repo;

    private List<Channel> channels = Collections.emptyList();
    private int currentIndex = 0;
    private int previousIndex = -1;
    private boolean isGlobal = false;

    private ExoPlayer player;
    private DefaultTrackSelector trackSelector;
    private LoudnessEnhancer loudnessEnhancer;
    private AudioManager audioManager;
    private final StreamRecorder recorder = new StreamRecorder();

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean controlsVisible = true;
    private boolean screenLocked = false;
    private boolean userPaused = false;
    private boolean showStatsHud = false;
    private boolean smoothBufferMode = true; // Persistent: true = ~20s buffer-free RAM mode, false = low-latency LIVE
    private int audioBoostPercent = 100; // 100, 150, 200
    private int currentResizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT;
    private int selectedQualityHeight = 0; // 0 = Auto
    private long sleepDeadlineMs = 0L;

    // Reconnect & failover state
    private int freshReconnectAttempts = 0;
    private List<Channel> activeBackups = Collections.emptyList();
    private int backupCursor = 0;
    private String activePlayingUrl = "";
    private String activeMimeHint = null;
    private int mimeFallbackStep = 0;
    private boolean reportedPlaybackOk = false;

    // Views
    private PlayerView playerView;
    private View controlsOverlay;
    private View bufferingOverlay;
    private TextView tvBufferMsg;
    private TextView tvGestureOsd;
    private TextView tvStatsHud;
    private View recStatusPill;
    private TextView tvRecStatus;
    private ImageButton btnUnlockScreen;
    private TextView tvChannelTitle;
    private TextView tvLivePill;
    private TextView tvVideoRes;
    private TextView tvSleepBadge;
    private TextView btnGoLive;
    private ImageButton btnPlayerFav;
    private ImageButton btnPlayPause;
    private ImageButton btnRecord;
    private View drawerBackdrop;
    private EditText drawerSearch;
    private RecyclerView drawerRecycler;
    private DrawerAdapter drawerAdapter;

    // Touch gesture tracking
    private GestureDetector gestureDetector;
    private boolean dragging = false;
    private boolean dragLeftSide = false;
    private float dragStartY = 0f;
    private float startBrightness = 0.5f;
    private int startVolumeLevel = 0;
    private int maxVolumeLevel = 15;

    private final Runnable hideControlsTask = () -> {
        if (player != null && player.isPlaying() && !isDrawerOpen() && !screenLocked) {
            setControlsVisible(false);
        }
    };

    private final Runnable hideOsdTask = () -> tvGestureOsd.setVisibility(View.GONE);

    private final Runnable stallWatchdog = () -> {
        if (player != null && !userPaused && player.getPlaybackState() == Player.STATE_BUFFERING) {
            attemptSilentRecovery("বাফারিং হচ্ছে — পুনরায় সংযুক্ত হচ্ছে…");
        }
    };

    private final Runnable hudTickTask = new Runnable() {
        @Override
        public void run() {
            updateStatsAndTimers();
            handler.postDelayed(this, 1000L);
        }
    };

    private final BroadcastReceiver pipReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!ACTION_PIP_CTRL.equals(intent.getAction())) return;
            int cmd = intent.getIntExtra(EXTRA_PIP_CMD, 0);
            if (cmd == PIP_PREV) {
                zapChannel(-1);
            } else if (cmd == PIP_NEXT) {
                zapChannel(1);
            } else if (cmd == PIP_TOGGLE) {
                togglePlayPause();
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_player);

        app = TarangoApp.get();
        proxy = app.getProxy();
        favorites = app.getFavorites();
        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (audioManager != null) {
            maxVolumeLevel = Math.max(1, audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        }

        channels = PlaybackSession.getList();
        currentIndex = PlaybackSession.getIndex();
        isGlobal = PlaybackSession.isGlobal();
        repo = app.getRepo(isGlobal);

        if (channels.isEmpty()) {
            finish();
            return;
        }

        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        smoothBufferMode = prefs.getBoolean(KEY_SMOOTH_BUFFER, true);

        bindViews();
        initPlayer();
        setupDrawer();
        setupButtons();
        setupGestures();
        registerPipReceiver();
        updateLatencyModeUi();
        enterImmersiveMode();

        app.setPlaybackActive(true);
        playChannelAt(currentIndex, false);
        handler.post(hudTickTask);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        channels = PlaybackSession.getList();
        currentIndex = PlaybackSession.getIndex();
        isGlobal = PlaybackSession.isGlobal();
        repo = app.getRepo(isGlobal);
        if (!channels.isEmpty()) {
            playChannelAt(currentIndex, false);
        }
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
            && player != null
            && player.isPlaying()
            && !isInPictureInPictureMode()) {
            enterPipNow();
        }
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPip, Configuration newConfig) {
        super.onPictureInPictureModeChanged(isInPip, newConfig);
        if (isInPip) {
            setControlsVisible(false);
            drawerBackdrop.setVisibility(View.GONE);
            btnUnlockScreen.setVisibility(View.GONE);
            tvStatsHud.setVisibility(View.GONE);
            updatePipParams();
        } else {
            enterImmersiveMode();
            setControlsVisible(true);
            scheduleAutoHide();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode()) {
            // User dismissed PiP window -> finish cleanly
            finish();
        }
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        recorder.stop();
        try { unregisterReceiver(pipReceiver); } catch (Exception ignored) {}
        releaseEnhancer();
        if (player != null) {
            player.release();
            player = null;
        }
        app.setPlaybackActive(false);
        super.onDestroy();
    }

    private void bindViews() {
        playerView = findViewById(R.id.playerView);
        controlsOverlay = findViewById(R.id.controlsOverlay);
        bufferingOverlay = findViewById(R.id.bufferingOverlay);
        tvBufferMsg = findViewById(R.id.tvBufferMsg);
        tvGestureOsd = findViewById(R.id.tvGestureOsd);
        tvStatsHud = findViewById(R.id.tvStatsHud);
        recStatusPill = findViewById(R.id.recStatusPill);
        tvRecStatus = findViewById(R.id.tvRecStatus);
        btnUnlockScreen = findViewById(R.id.btnUnlockScreen);
        tvChannelTitle = findViewById(R.id.tvChannelTitle);
        tvLivePill = findViewById(R.id.tvLivePill);
        tvVideoRes = findViewById(R.id.tvVideoRes);
        tvSleepBadge = findViewById(R.id.tvSleepBadge);
        btnGoLive = findViewById(R.id.btnGoLive);
        btnPlayerFav = findViewById(R.id.btnPlayerFav);
        btnPlayPause = findViewById(R.id.btnPlayPause);
        btnRecord = findViewById(R.id.btnRecord);
        drawerBackdrop = findViewById(R.id.drawerBackdrop);
        drawerSearch = findViewById(R.id.drawerSearch);
        drawerRecycler = findViewById(R.id.drawerRecycler);
    }

    private void initPlayer() {
        releaseEnhancer();
        if (player != null) {
            playerView.setPlayer(null);
            player.release();
            player = null;
        }
        trackSelector = new DefaultTrackSelector(this);
        // Pure RAM buffer (0 MB disk storage).
        // Smooth mode (~20s target, 35s cap ≈ 8-12 MB RAM) absorbs Wi-Fi/CDN hiccups cleanly;
        // Live mode (6s-15s cap) stays tight on the real-time broadcast edge for live sports.
        DefaultLoadControl loadControl = smoothBufferMode
            ? new DefaultLoadControl.Builder()
                .setBufferDurationsMs(20_000, 35_000, 1_500, 4_000)
                .build()
            : new DefaultLoadControl.Builder()
                .setBufferDurationsMs(6_000, 15_000, 1_000, 2_000)
                .build();

        player = new ExoPlayer.Builder(this)
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl)
            .build();
        player.setPlayWhenReady(true);
        playerView.setPlayer(player);
        playerView.setResizeMode(currentResizeMode);

        player.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int state) {
                handler.removeCallbacks(stallWatchdog);
                if (state == Player.STATE_BUFFERING) {
                    bufferingOverlay.setVisibility(View.VISIBLE);
                    if (!userPaused) {
                        handler.postDelayed(stallWatchdog, STALL_TIMEOUT_MS);
                    }
                } else if (state == Player.STATE_READY) {
                    bufferingOverlay.setVisibility(View.GONE);
                    freshReconnectAttempts = 0;
                    if (!reportedPlaybackOk && currentIndex < channels.size()) {
                        reportedPlaybackOk = true;
                        repo.reportPlaybackSuccess(channels.get(currentIndex));
                    }
                    scheduleAutoHide();
                    updatePipParams();
                } else if (state == Player.STATE_ENDED) {
                    // Live streams should never stay ended — silently reconnect with fresh session!
                    if (!userPaused) {
                        attemptSilentRecovery("সংযোগ নবায়ন হচ্ছে…");
                    }
                }
            }

            @Override
            public void onIsPlayingChanged(boolean isPlaying) {
                btnPlayPause.setImageResource(isPlaying ? R.drawable.ic_pause : R.drawable.ic_play);
                updatePipParams();
                if (isPlaying) {
                    scheduleAutoHide();
                }
            }

            @Override
            public void onAudioSessionIdChanged(int audioSessionId) {
                attachLoudnessEnhancer(audioSessionId);
            }

            @Override
            public void onVideoSizeChanged(@NonNull VideoSize videoSize) {
                if (videoSize.height > 0) {
                    tvVideoRes.setVisibility(View.VISIBLE);
                    tvVideoRes.setText(videoSize.height + "p");
                }
                updatePipParams();
            }

            @Override
            public void onPlayerError(@NonNull PlaybackException error) {
                if (!userPaused) {
                    if (isBehindLiveWindow(error) && player != null) {
                        player.seekToDefaultPosition();
                        player.prepare();
                        return;
                    }
                    if (tryAlternateMimeFormat()) {
                        return;
                    }
                    attemptSilentRecovery("পুনরায় সংযোগের চেষ্টা চলছে…");
                }
            }
        });
    }

    private void playChannelAt(int index, boolean forceFresh) {
        if (channels.isEmpty()) return;
        int wrapped = ((index % channels.size()) + channels.size()) % channels.size();
        if (wrapped != currentIndex) {
            previousIndex = currentIndex;
        }
        currentIndex = wrapped;
        PlaybackSession.setIndex(currentIndex);

        if (recorder.isRecording()) {
            recorder.stop();
        }

        Channel ch = channels.get(currentIndex);
        activePlayingUrl = ch.url;
        activeMimeHint = LocalStreamProxy.initialMimeHint(ch.url);
        mimeFallbackStep = 0;
        freshReconnectAttempts = 0;
        activeBackups = repo.backups(ch.url, ch.key);
        backupCursor = 0;
        reportedPlaybackOk = false;
        userPaused = false;
        selectedQualityHeight = 0;
        trackSelector.setParameters(trackSelector.buildUponParameters().clearOverridesOfType(C.TRACK_TYPE_VIDEO));

        app.getRecentHistory().record(ch, isGlobal);
        updateChannelHeader(ch);
        loadStreamUrl(ch.url, forceFresh, "লোড হচ্ছে…");
        prewarmNeighbors();

        if (drawerAdapter != null) {
            drawerAdapter.setActiveUrl(ch.url);
        }
    }

    private void loadStreamUrl(String upstreamUrl, boolean fresh, String statusMsg) {
        if (player == null) return;
        activePlayingUrl = upstreamUrl;
        tvBufferMsg.setText(statusMsg);
        bufferingOverlay.setVisibility(View.VISIBLE);
        handler.removeCallbacks(stallWatchdog);
        handler.postDelayed(stallWatchdog, STALL_TIMEOUT_MS);

        String playUrl = proxy.buildStreamUrl(upstreamUrl, fresh);
        MediaItem.LiveConfiguration liveCfg = smoothBufferMode
            ? new MediaItem.LiveConfiguration.Builder()
                .setTargetOffsetMs(SMOOTH_TARGET_OFFSET_MS)
                .setMinOffsetMs(15_000L)
                .setMaxOffsetMs(32_000L)
                .setMinPlaybackSpeed(0.97f)
                .setMaxPlaybackSpeed(1.02f)
                .build()
            : new MediaItem.LiveConfiguration.Builder()
                .setTargetOffsetMs(LIVE_TARGET_OFFSET_MS)
                .setMinOffsetMs(2_000L)
                .setMaxOffsetMs(8_000L)
                .setMinPlaybackSpeed(0.98f)
                .setMaxPlaybackSpeed(1.04f)
                .build();

        MediaItem.Builder mb = new MediaItem.Builder()
            .setUri(Uri.parse(playUrl))
            .setLiveConfiguration(liveCfg);
        if (activeMimeHint != null) {
            mb.setMimeType(activeMimeHint);
        }
        player.setMediaItem(mb.build());
        player.prepare();
        player.setPlayWhenReady(true);
    }

    private static boolean isBehindLiveWindow(PlaybackException e) {
        if (e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) return true;
        Throwable cause = e.getCause();
        while (cause != null) {
            if (cause instanceof BehindLiveWindowException) return true;
            cause = cause.getCause();
        }
        return false;
    }

    private void togglePlaybackLatencyMode() {
        smoothBufferMode = !smoothBufferMode;
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SMOOTH_BUFFER, smoothBufferMode)
            .apply();
        updateLatencyModeUi();
        showOsd(smoothBufferMode
            ? "🛡 স্মুথ মোড চালু (~২০s বাফার-ফ্রি)"
            : "● লাইভ মোড চালু (রিয়েল-টাইম)");

        initPlayer();
        if (!activePlayingUrl.isEmpty()) {
            loadStreamUrl(activePlayingUrl, false,
                smoothBufferMode ? "স্মুথ বাফার চালু হচ্ছে…" : "লাইভ মোড চালু হচ্ছে…");
        }
        scheduleAutoHide();
    }

    private void updateLatencyModeUi() {
        int smoothColor = ContextCompat.getColor(this, R.color.accent_local);
        int liveColor = ContextCompat.getColor(this, R.color.live_red);
        if (smoothBufferMode) {
            if (tvLivePill != null) {
                tvLivePill.setText("🛡 স্মুথ ~২০s");
                tvLivePill.setBackgroundResource(R.drawable.bg_pill_local_active);
                tvLivePill.setTextColor(smoothColor);
            }
            if (btnGoLive != null) {
                btnGoLive.setText("🛡 ২০s");
                btnGoLive.setBackgroundResource(R.drawable.bg_pill_local_active);
                btnGoLive.setTextColor(smoothColor);
            }
        } else {
            if (tvLivePill != null) {
                tvLivePill.setText("● LIVE");
                tvLivePill.setBackgroundResource(R.drawable.bg_live_pill);
                tvLivePill.setTextColor(liveColor);
            }
            if (btnGoLive != null) {
                btnGoLive.setText("● LIVE");
                btnGoLive.setBackgroundResource(R.drawable.bg_live_pill);
                btnGoLive.setTextColor(liveColor);
            }
        }
    }

    /** Cycles HLS -> Progressive -> DASH if the server returns a different format than its URL implies. */
    private boolean tryAlternateMimeFormat() {
        if (activePlayingUrl.isEmpty() || mimeFallbackStep >= 2) return false;
        mimeFallbackStep++;
        if (mimeFallbackStep == 1) {
            activeMimeHint = "application/x-mpegURL".equals(activeMimeHint) ? null : "application/x-mpegURL";
        } else {
            activeMimeHint = "application/dash+xml";
        }
        loadStreamUrl(activePlayingUrl, false, "ফরম্যাট যাচাই হচ্ছে…");
        return true;
    }

    private void attemptSilentRecovery(String msg) {
        if (channels.isEmpty()) return;
        Channel ch = channels.get(currentIndex);
        if (freshReconnectAttempts < 2) {
            freshReconnectAttempts++;
            mimeFallbackStep = 0;
            activeMimeHint = LocalStreamProxy.initialMimeHint(activePlayingUrl.isEmpty() ? ch.url : activePlayingUrl);
            loadStreamUrl(activePlayingUrl.isEmpty() ? ch.url : activePlayingUrl, true, msg);
            return;
        }
        if (backupCursor < activeBackups.size()) {
            Channel backup = activeBackups.get(backupCursor++);
            freshReconnectAttempts = 0;
            mimeFallbackStep = 0;
            activeMimeHint = LocalStreamProxy.initialMimeHint(backup.url);
            loadStreamUrl(backup.url, true, "বিকল্প সার্ভারে যুক্ত হচ্ছে…");
            return;
        }
        // Final retry on primary after short backoff, and report failure to repo (never removes immediately!)
        repo.reportPlaybackFailure(ch);
        bufferingOverlay.setVisibility(View.GONE);
        showOsd("সংযোগ বিচ্ছিন্ন — আবার চেষ্টা করতে ট্যাপ করুন");
    }

    private void prewarmNeighbors() {
        if (channels.size() <= 1) return;
        List<String> neighbors = new ArrayList<>(2);
        neighbors.add(channels.get((currentIndex + 1) % channels.size()).url);
        if (channels.size() > 2) {
            neighbors.add(channels.get((currentIndex - 1 + channels.size()) % channels.size()).url);
        }
        proxy.prewarmChannels(neighbors);
    }

    private void updateChannelHeader(Channel ch) {
        Guide.DisplayInfo di = Guide.parseDisplay(ch.title);
        tvChannelTitle.setText(Guide.digits(currentIndex + 1) + ". " + di.cleanTitle);
        tvVideoRes.setVisibility(View.GONE);
        updateFavButton(ch);
    }

    private void updateFavButton(Channel ch) {
        boolean fav = favorites.isFavorite(ch.url);
        btnPlayerFav.setImageResource(fav ? R.drawable.ic_star_filled : R.drawable.ic_star_outline);
        int tint = ContextCompat.getColor(this, fav ? R.color.star_gold : R.color.text_primary);
        btnPlayerFav.setImageTintList(ColorStateList.valueOf(tint));
    }

    private void zapChannel(int delta) {
        playChannelAt(currentIndex + delta, false);
        setControlsVisible(true);
        scheduleAutoHide();
    }

    private void togglePlayPause() {
        if (player == null) return;
        if (player.isPlaying()) {
            userPaused = true;
            player.pause();
            showOsd("বিরতি");
            handler.removeCallbacks(hideControlsTask);
        } else {
            userPaused = false;
            if (player.getPlaybackState() == Player.STATE_ENDED
                || player.getPlaybackState() == Player.STATE_IDLE) {
                loadStreamUrl(activePlayingUrl, true, "পুনরায় চালু হচ্ছে…");
            } else {
                player.play();
            }
            showOsd("চলছে ▶");
            scheduleAutoHide();
        }
    }

    private void setupButtons() {
        findViewById(R.id.btnBack).setOnClickListener(v -> finish());

        btnPlayerFav.setOnClickListener(v -> {
            if (channels.isEmpty()) return;
            Channel ch = channels.get(currentIndex);
            boolean added = favorites.toggle(ch);
            updateFavButton(ch);
            showOsd(added ? "★ পছন্দের তালিকায় যোগ হয়েছে" : "পছন্দের তালিকা থেকে সরানো হয়েছে");
            scheduleAutoHide();
        });

        findViewById(R.id.btnPip).setOnClickListener(v -> enterPipNow());

        findViewById(R.id.btnPlayerMultiView).setOnClickListener(v -> {
            PlaybackSession.set(channels, currentIndex, isGlobal);
            startActivity(new Intent(this, MultiViewActivity.class));
            finish();
        });

        findViewById(R.id.btnOpenDrawer).setOnClickListener(v -> openDrawer());
        findViewById(R.id.btnCloseDrawer).setOnClickListener(v -> closeDrawer());
        drawerBackdrop.setOnClickListener(v -> closeDrawer());

        findViewById(R.id.btnSettings).setOnClickListener(v -> showSettingsDialog());

        findViewById(R.id.btnLock).setOnClickListener(v -> {
            screenLocked = true;
            setControlsVisible(false);
            btnUnlockScreen.setVisibility(View.VISIBLE);
            showOsd("স্ক্রিন লক করা হয়েছে");
        });

        btnUnlockScreen.setOnClickListener(v -> {
            screenLocked = false;
            btnUnlockScreen.setVisibility(View.GONE);
            setControlsVisible(true);
            scheduleAutoHide();
            showOsd("স্ক্রিন আনলক হয়েছে");
        });

        findViewById(R.id.btnPrevChannel).setOnClickListener(v -> zapChannel(-1));
        btnPlayPause.setOnClickListener(v -> togglePlayPause());
        findViewById(R.id.btnNextChannel).setOnClickListener(v -> zapChannel(1));

        findViewById(R.id.btnRewind10).setOnClickListener(v -> seekRelative(-10_000L));
        btnGoLive.setOnClickListener(v -> togglePlaybackLatencyMode());
        tvLivePill.setOnClickListener(v -> togglePlaybackLatencyMode());

        findViewById(R.id.btnFlipChannel).setOnClickListener(v -> {
            if (previousIndex >= 0 && previousIndex < channels.size() && previousIndex != currentIndex) {
                playChannelAt(previousIndex, false);
                showOsd("আগের চ্যানেল");
            } else {
                showOsd("আগের কোনো চ্যানেল নেই");
            }
            scheduleAutoHide();
        });

        btnRecord.setOnClickListener(v -> toggleRecording());
        findViewById(R.id.btnSnapshot).setOnClickListener(v -> takeSnapshot());
        findViewById(R.id.btnRotate).setOnClickListener(v -> toggleOrientation());
    }

    private void seekRelative(long deltaMs) {
        if (player == null) return;
        long pos = Math.max(0L, player.getCurrentPosition() + deltaMs);
        player.seekTo(pos);
        showOsd(deltaMs < 0 ? "⏪ ১০ সেকেন্ড পিছনে" : "⏩ এগিয়ে নেওয়া হয়েছে");
        scheduleAutoHide();
    }

    private void jumpToLiveEdge() {
        if (player == null) return;
        if (player.isCurrentMediaItemLive()) {
            player.seekToDefaultPosition();
        } else if (player.getDuration() != C.TIME_UNSET) {
            player.seekTo(player.getDuration());
        }
        showOsd("● LIVE এ ফিরে গেছেন");
        scheduleAutoHide();
    }

    private void toggleOrientation() {
        int cur = getResources().getConfiguration().orientation;
        if (cur == Configuration.ORIENTATION_LANDSCAPE) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT);
        } else {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        }
        scheduleAutoHide();
    }

    private void toggleRecording() {
        if (recorder.isRecording()) {
            recorder.stop();
            recStatusPill.setVisibility(View.GONE);
            btnRecord.setAlpha(1.0f);
            showOsd("রেকর্ডিং সংরক্ষণ হচ্ছে…");
            return;
        }
        if (channels.isEmpty()) return;
        Channel ch = channels.get(currentIndex);
        String url = proxy.buildStreamUrl(activePlayingUrl.isEmpty() ? ch.url : activePlayingUrl, false);
        boolean ok = recorder.start(this, url, ch.title, new StreamRecorder.Callback() {
            @Override
            public void onProgress(long elapsedMs, long bytesWritten) {
                handler.post(() -> {
                    recStatusPill.setVisibility(View.VISIBLE);
                    long sec = elapsedMs / 1000L;
                    String time = String.format(Locale.US, "%02d:%02d", sec / 60, sec % 60);
                    double mb = bytesWritten / (1024.0 * 1024.0);
                    tvRecStatus.setText(String.format(Locale.US, "REC %s · %.1f MB", time, mb));
                });
            }

            @Override
            public void onFinished(String savedLabel, long bytesWritten, String errorMsg) {
                handler.post(() -> {
                    recStatusPill.setVisibility(View.GONE);
                    btnRecord.setAlpha(1.0f);
                    if (errorMsg != null) {
                        Toast.makeText(PlayerActivity.this, "রেকর্ডিং ত্রুটি: " + errorMsg, Toast.LENGTH_SHORT).show();
                    } else if (bytesWritten > 0) {
                        Toast.makeText(PlayerActivity.this, "সংরক্ষিত হয়েছে: " + savedLabel, Toast.LENGTH_LONG).show();
                    }
                });
            }
        });
        if (ok) {
            recStatusPill.setVisibility(View.VISIBLE);
            tvRecStatus.setText("REC 00:00");
            btnRecord.setAlpha(0.55f);
            showOsd("● রেকর্ডিং শুরু হয়েছে");
        }
    }

    private void takeSnapshot() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            Toast.makeText(this, "স্ন্যাপশট Android 7+ প্রয়োজন", Toast.LENGTH_SHORT).show();
            return;
        }
        View surfaceView = playerView.getVideoSurfaceView();
        if (!(surfaceView instanceof SurfaceView) || surfaceView.getWidth() <= 0 || surfaceView.getHeight() <= 0) {
            showOsd("ভিডিও ফ্রেম প্রস্তুত নয়");
            return;
        }
        Bitmap bmp = Bitmap.createBitmap(surfaceView.getWidth(), surfaceView.getHeight(), Bitmap.Config.ARGB_8888);
        try {
            PixelCopy.request((SurfaceView) surfaceView, bmp, copyResult -> {
                if (copyResult == PixelCopy.SUCCESS) {
                    saveSnapshotBitmap(bmp);
                } else {
                    bmp.recycle();
                    showOsd("স্ন্যাপশট ব্যর্থ হয়েছে");
                }
            }, handler);
        } catch (Exception e) {
            bmp.recycle();
            showOsd("স্ন্যাপশট নেওয়া যায়নি");
        }
    }

    private void saveSnapshotBitmap(Bitmap bmp) {
        String title = channels.isEmpty() ? "Live" : channels.get(currentIndex).title;
        String safe = title.replaceAll("[^a-zA-Z0-9\\u0980-\\u09FF_-]+", "_");
        if (safe.length() > 24) safe = safe.substring(0, 24);
        String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        String name = "Tarango_" + safe + "_" + ts + ".png";

        new Thread(() -> {
            boolean saved = false;
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.Images.Media.DISPLAY_NAME, name);
                    cv.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
                    cv.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Tarango");
                    Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
                    if (uri != null) {
                        try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                            if (os != null) saved = bmp.compress(Bitmap.CompressFormat.PNG, 100, os);
                        }
                    }
                } else {
                    File dir = new File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                        "Tarango"
                    );
                    if (!dir.exists()) dir.mkdirs();
                    try (FileOutputStream fos = new FileOutputStream(new File(dir, name))) {
                        saved = bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
                    }
                }
            } catch (Exception ignored) {
            } finally {
                bmp.recycle();
            }
            final boolean ok = saved;
            handler.post(() -> showOsd(ok ? "📷 স্ক্রিনশট সংরক্ষিত হয়েছে" : "স্ক্রিনশট সংরক্ষণ ব্যর্থ"));
        }, "tarango-snap").start();
    }

    // ---------- Settings Sheet (Quality, Aspect, Sleep Timer, Audio Boost, Stats HUD) ----------

    private void showSettingsDialog() {
        handler.removeCallbacks(hideControlsTask);
        String qualityLabel = selectedQualityHeight == 0 ? "স্বয়ংক্রিয় (Auto)" : (selectedQualityHeight + "p");
        String aspectLabel = resizeModeName(currentResizeMode);
        String sleepLabel = sleepDeadlineMs > System.currentTimeMillis()
            ? (((sleepDeadlineMs - System.currentTimeMillis()) / 60_000L + 1) + " মিনিট বাকি")
            : "বন্ধ";
        String boostLabel = Guide.digits(audioBoostPercent) + "%";
        String statsLabel = showStatsHud ? "চালু" : "বন্ধ";
        String modeLabel = smoothBufferMode ? "স্মুথ (~২০s বাফার-ফ্রি)" : "লাইভ (রিয়েল-টাইম)";

        String[] items = {
            "প্লেব্যাক মোড: " + modeLabel,
            "ভিডিও কোয়ালিটি: " + qualityLabel,
            "স্ক্রিন অনুপাত (Aspect): " + aspectLabel,
            "অডিও বুস্ট: " + boostLabel,
            "স্লিপ টাইমার: " + sleepLabel,
            "লাইভ স্ট্যাটস HUD: " + statsLabel
        };

        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.player_settings)
            .setItems(items, (d, which) -> {
                switch (which) {
                    case 0: togglePlaybackLatencyMode(); break;
                    case 1: showQualityPicker(); break;
                    case 2: showAspectPicker(); break;
                    case 3: showAudioBoostPicker(); break;
                    case 4: showSleepTimerPicker(); break;
                    case 5:
                        showStatsHud = !showStatsHud;
                        tvStatsHud.setVisibility(showStatsHud ? View.VISIBLE : View.GONE);
                        scheduleAutoHide();
                        break;
                }
            })
            .setOnDismissListener(d -> scheduleAutoHide())
            .show();
    }

    private void showQualityPicker() {
        if (player == null) return;
        Map<Integer, TrackSelectionOverride> byHeight = new LinkedHashMap<>();
        Tracks tracks = player.getCurrentTracks();
        for (Tracks.Group g : tracks.getGroups()) {
            if (g.getType() != C.TRACK_TYPE_VIDEO) continue;
            TrackGroup tg = g.getMediaTrackGroup();
            for (int i = 0; i < tg.length; i++) {
                if (!g.isTrackSupported(i)) continue;
                Format fmt = tg.getFormat(i);
                if (fmt.height > 0 && !byHeight.containsKey(fmt.height)) {
                    byHeight.put(fmt.height, new TrackSelectionOverride(tg, i));
                }
            }
        }
        List<Integer> heights = new ArrayList<>(byHeight.keySet());
        Collections.sort(heights, Collections.reverseOrder());

        String[] labels = new String[heights.size() + 1];
        labels[0] = "স্বয়ংক্রিয় (Auto)" + (selectedQualityHeight == 0 ? " ✓" : "");
        for (int i = 0; i < heights.size(); i++) {
            int h = heights.get(i);
            labels[i + 1] = h + "p" + (selectedQualityHeight == h ? " ✓" : "");
        }

        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("ভিডিও কোয়ালিটি")
            .setItems(labels, (d, which) -> {
                if (which == 0) {
                    selectedQualityHeight = 0;
                    trackSelector.setParameters(
                        trackSelector.buildUponParameters().clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                    );
                    showOsd("কোয়ালিটি: স্বয়ংক্রিয়");
                } else {
                    int h = heights.get(which - 1);
                    selectedQualityHeight = h;
                    TrackSelectionOverride ov = byHeight.get(h);
                    if (ov != null) {
                        trackSelector.setParameters(
                            trackSelector.buildUponParameters()
                                .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                                .setOverrideForType(ov)
                        );
                    }
                    showOsd("কোয়ালিটি: " + h + "p");
                }
            })
            .show();
    }

    private void showAspectPicker() {
        final int[] modes = {
            AspectRatioFrameLayout.RESIZE_MODE_FIT,
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
            AspectRatioFrameLayout.RESIZE_MODE_FILL,
            AspectRatioFrameLayout.RESIZE_MODE_FIXED_WIDTH
        };
        final String[] labels = {"Fit (স্বাভাবিক)", "Zoom (পূর্ণ স্ক্রিন)", "Stretch (টেনে বড়)", "Fixed Width"};
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("স্ক্রিন অনুপাত")
            .setItems(labels, (d, which) -> {
                currentResizeMode = modes[which];
                playerView.setResizeMode(currentResizeMode);
                showOsd("অনুপাত: " + labels[which]);
            })
            .show();
    }

    private void showAudioBoostPicker() {
        final int[] levels = {100, 150, 200};
        final String[] labels = {"১০০% (স্বাভাবিক)", "১৫০% (মাঝারি বুস্ট)", "২০০% (সর্বোচ্চ বুস্ট)"};
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("অডিও বুস্ট")
            .setItems(labels, (d, which) -> {
                audioBoostPercent = levels[which];
                applyAudioBoost();
                showOsd("অডিও বুস্ট: " + Guide.digits(audioBoostPercent) + "%");
            })
            .show();
    }

    private void showSleepTimerPicker() {
        final int[] mins = {0, 15, 30, 45, 60, 90};
        final String[] labels = {"বন্ধ", "১৫ মিনিট", "৩০ মিনিট", "৪৫ মিনিট", "৬০ মিনিট", "৯০ মিনিট"};
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("স্লিপ টাইমার")
            .setItems(labels, (d, which) -> {
                int m = mins[which];
                if (m <= 0) {
                    sleepDeadlineMs = 0L;
                    tvSleepBadge.setVisibility(View.GONE);
                    showOsd("স্লিপ টাইমার বন্ধ");
                } else {
                    sleepDeadlineMs = System.currentTimeMillis() + m * 60_000L;
                    showOsd("স্লিপ টাইমার: " + labels[which]);
                }
            })
            .show();
    }

    private String resizeModeName(int mode) {
        if (mode == AspectRatioFrameLayout.RESIZE_MODE_ZOOM) return "Zoom";
        if (mode == AspectRatioFrameLayout.RESIZE_MODE_FILL) return "Stretch";
        if (mode == AspectRatioFrameLayout.RESIZE_MODE_FIXED_WIDTH) return "Fixed Width";
        return "Fit";
    }

    private void attachLoudnessEnhancer(int sessionId) {
        releaseEnhancer();
        if (sessionId == C.AUDIO_SESSION_ID_UNSET || sessionId <= 0) return;
        try {
            loudnessEnhancer = new LoudnessEnhancer(sessionId);
            applyAudioBoost();
        } catch (Throwable ignored) {
            loudnessEnhancer = null;
        }
    }

    private void applyAudioBoost() {
        if (loudnessEnhancer == null) return;
        try {
            if (audioBoostPercent <= 100) {
                loudnessEnhancer.setTargetGain(0);
                loudnessEnhancer.setEnabled(false);
            } else {
                int gainMb = (audioBoostPercent - 100) * 12; // up to +1200 mB (~+12 dB)
                loudnessEnhancer.setTargetGain(gainMb);
                loudnessEnhancer.setEnabled(true);
            }
        } catch (Throwable ignored) {}
    }

    private void releaseEnhancer() {
        if (loudnessEnhancer != null) {
            try { loudnessEnhancer.release(); } catch (Throwable ignored) {}
            loudnessEnhancer = null;
        }
    }

    // ---------- Touch Gestures (Brightness, Volume/Boost, Double-Tap) ----------

    private void setupGestures() {
        gestureDetector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onSingleTapConfirmed(@NonNull MotionEvent e) {
                if (screenLocked) {
                    btnUnlockScreen.setVisibility(
                        btnUnlockScreen.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE
                    );
                    return true;
                }
                setControlsVisible(!controlsVisible);
                if (controlsVisible) scheduleAutoHide();
                return true;
            }

            @Override
            public boolean onDoubleTap(@NonNull MotionEvent e) {
                if (screenLocked) return true;
                float w = playerView.getWidth();
                if (w <= 0) return true;
                float x = e.getX();
                if (x < w * 0.33f) {
                    seekRelative(-10_000L);
                } else if (x > w * 0.67f) {
                    jumpToLiveEdge();
                } else {
                    togglePlayPause();
                }
                return true;
            }
        });

        playerView.setOnTouchListener((v, ev) -> {
            if (isDrawerOpen()) return false;
            gestureDetector.onTouchEvent(ev);
            if (screenLocked) return true;

            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    dragging = false;
                    dragStartY = ev.getY();
                    dragLeftSide = ev.getX() < (v.getWidth() * 0.5f);
                    WindowManager.LayoutParams lp = getWindow().getAttributes();
                    startBrightness = lp.screenBrightness < 0 ? 0.5f : lp.screenBrightness;
                    if (audioManager != null) {
                        startVolumeLevel = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
                    }
                    return true;

                case MotionEvent.ACTION_MOVE:
                    float dy = dragStartY - ev.getY();
                    if (!dragging && Math.abs(dy) > 28f) {
                        dragging = true;
                    }
                    if (dragging && v.getHeight() > 0) {
                        float frac = dy / (v.getHeight() * 0.65f);
                        if (dragLeftSide) {
                            float nextB = Math.max(0.02f, Math.min(1.0f, startBrightness + frac));
                            WindowManager.LayoutParams p = getWindow().getAttributes();
                            p.screenBrightness = nextB;
                            getWindow().setAttributes(p);
                            showOsd("☀ উজ্জ্বলতা " + Guide.digits(Math.round(nextB * 100f)) + "%");
                        } else if (audioManager != null) {
                            int target = Math.max(0, Math.min(maxVolumeLevel,
                                Math.round(startVolumeLevel + frac * maxVolumeLevel)));
                            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
                            int pct = Math.round((target * 100f) / maxVolumeLevel);
                            showOsd("🔊 সাউন্ড " + Guide.digits(pct) + "%");
                        }
                    }
                    return true;

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    dragging = false;
                    return true;
            }
            return false;
        });
    }

    // ---------- Quick Channel Drawer ----------

    private void setupDrawer() {
        drawerRecycler.setLayoutManager(new LinearLayoutManager(this));
        drawerAdapter = new DrawerAdapter(channels, (ch, originalIdx) -> {
            closeDrawer();
            playChannelAt(originalIdx, false);
        });
        drawerRecycler.setAdapter(drawerAdapter);

        drawerSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {}

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
                drawerAdapter.filter(s != null ? s.toString() : "");
            }
        });
    }

    private void openDrawer() {
        handler.removeCallbacks(hideControlsTask);
        drawerBackdrop.setVisibility(View.VISIBLE);
        if (currentIndex >= 0 && currentIndex < channels.size()) {
            drawerRecycler.scrollToPosition(Math.max(0, currentIndex - 3));
        }
    }

    private void closeDrawer() {
        drawerBackdrop.setVisibility(View.GONE);
        scheduleAutoHide();
    }

    private boolean isDrawerOpen() {
        return drawerBackdrop != null && drawerBackdrop.getVisibility() == View.VISIBLE;
    }

    // ---------- Native Android Picture-in-Picture ----------

    private void enterPipNow() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            Toast.makeText(this, "PiP মোড Android 8+ এ সমর্থিত", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            enterPictureInPictureMode(buildPipParams());
        } catch (Exception e) {
            Toast.makeText(this, "PiP চালু করা যায়নি", Toast.LENGTH_SHORT).show();
        }
    }

    private void updatePipParams() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                setPictureInPictureParams(buildPipParams());
            } catch (Exception ignored) {}
        }
    }

    private PictureInPictureParams buildPipParams() {
        Rational ratio = new Rational(16, 9);
        if (player != null) {
            VideoSize vs = player.getVideoSize();
            if (vs.width > 0 && vs.height > 0) {
                float r = (float) vs.width / vs.height;
                if (r >= 0.45f && r <= 2.35f) {
                    ratio = new Rational(vs.width, vs.height);
                }
            }
        }
        List<RemoteAction> actions = new ArrayList<>(3);
        actions.add(makePipAction(R.drawable.ic_prev, "Prev", PIP_PREV));
        boolean playing = player != null && player.isPlaying();
        actions.add(makePipAction(playing ? R.drawable.ic_pause : R.drawable.ic_play, "PlayPause", PIP_TOGGLE));
        actions.add(makePipAction(R.drawable.ic_next, "Next", PIP_NEXT));

        PictureInPictureParams.Builder b = new PictureInPictureParams.Builder()
            .setAspectRatio(ratio)
            .setActions(actions);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            b.setAutoEnterEnabled(playing);
        }
        return b.build();
    }

    private RemoteAction makePipAction(int iconRes, String title, int cmd) {
        Intent i = new Intent(ACTION_PIP_CTRL).setPackage(getPackageName()).putExtra(EXTRA_PIP_CMD, cmd);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT
            | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent pi = PendingIntent.getBroadcast(this, cmd, i, flags);
        return new RemoteAction(Icon.createWithResource(this, iconRes), title, title, pi);
    }

    private void registerPipReceiver() {
        IntentFilter filter = new IntentFilter(ACTION_PIP_CTRL);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(pipReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(pipReceiver, filter);
        }
    }

    // ---------- HUD, Sleep Timer & Visibility Helpers ----------

    private void updateStatsAndTimers() {
        long now = System.currentTimeMillis();
        if (sleepDeadlineMs > 0L) {
            long rem = sleepDeadlineMs - now;
            if (rem <= 0L) {
                sleepDeadlineMs = 0L;
                Toast.makeText(this, "স্লিপ টাইমার শেষ — প্লেয়ার বন্ধ হচ্ছে", Toast.LENGTH_LONG).show();
                finish();
                return;
            }
            long mins = (rem / 60_000L) + 1;
            tvSleepBadge.setVisibility(View.VISIBLE);
            tvSleepBadge.setText("⏱ " + Guide.digits((int) mins) + "মি");
        } else {
            tvSleepBadge.setVisibility(View.GONE);
        }

        if (showStatsHud && player != null) {
            Format vf = player.getVideoFormat();
            Format af = player.getAudioFormat();
            String res = vf != null ? (vf.width + "x" + vf.height + " @" + Math.round(vf.frameRate) + "fps") : "--";
            String vCodec = vf != null && vf.codecs != null ? vf.codecs : "--";
            String aCodec = af != null && af.codecs != null ? af.codecs : "--";
            int kbps = vf != null && vf.bitrate > 0 ? (vf.bitrate / 1000) : 0;
            long bufSec = Math.max(0L, (player.getBufferedPosition() - player.getCurrentPosition()) / 1000L);
            String modeTag = smoothBufferMode ? "SMOOTH (~20s)" : "LIVE";
            tvStatsHud.setText(
                "MODE: " + modeTag + " · BUF: " + bufSec + "s\n"
                + "VIDEO: " + res + " (" + vCodec + ")\n"
                + "AUDIO: " + aCodec + " · BOOST: " + audioBoostPercent + "%\n"
                + "BITRATE: " + (kbps > 0 ? (kbps + " kbps") : "HLS ABR")
            );
        }
    }

    private void setControlsVisible(boolean visible) {
        controlsVisible = visible;
        controlsOverlay.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (!visible) {
            enterImmersiveMode();
        }
    }

    private void scheduleAutoHide() {
        handler.removeCallbacks(hideControlsTask);
        handler.postDelayed(hideControlsTask, AUTO_HIDE_DELAY_MS);
    }

    private void showOsd(String text) {
        tvGestureOsd.setText(text);
        tvGestureOsd.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideOsdTask);
        handler.postDelayed(hideOsdTask, 1400L);
    }

    private void enterImmersiveMode() {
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
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            );
        }
    }

    // ---------- Quick Drawer Adapter ----------

    private interface OnDrawerPick {
        void onPick(Channel ch, int originalIndex);
    }

    private static final class DrawerEntry {
        final Channel channel;
        final int originalIndex;

        DrawerEntry(Channel channel, int originalIndex) {
            this.channel = channel;
            this.originalIndex = originalIndex;
        }
    }

    private static final class DrawerAdapter extends RecyclerView.Adapter<DrawerAdapter.VH> {
        private final List<DrawerEntry> all = new ArrayList<>();
        private final List<DrawerEntry> shown = new ArrayList<>();
        private final OnDrawerPick onPick;
        private String activeUrl = "";

        DrawerAdapter(List<Channel> channels, OnDrawerPick onPick) {
            this.onPick = onPick;
            for (int i = 0; i < channels.size(); i++) {
                DrawerEntry e = new DrawerEntry(channels.get(i), i);
                all.add(e);
                shown.add(e);
            }
        }

        void setActiveUrl(String url) {
            this.activeUrl = url != null ? url : "";
            notifyDataSetChanged();
        }

        void filter(String raw) {
            String q = Guide.searchKey(raw);
            shown.clear();
            if (q.isEmpty()) {
                shown.addAll(all);
            } else {
                for (DrawerEntry e : all) {
                    if (e.channel.search.contains(q)) shown.add(e);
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
            DrawerEntry e = shown.get(pos);
            h.tvIdx.setText(Guide.digits(e.originalIndex + 1));
            h.tvTitle.setText(Guide.parseDisplay(e.channel.title).cleanTitle);
            boolean active = e.channel.url.equals(activeUrl);
            h.root.setBackgroundResource(active ? R.drawable.bg_pill_local_active : R.drawable.bg_log_bar);
            h.tvBadge.setVisibility(active ? View.VISIBLE : View.GONE);
            h.tvBadge.setText("● চলছে");
            h.root.setOnClickListener(v -> onPick.onPick(e.channel, e.originalIndex));
        }

        @Override
        public int getItemCount() {
            return shown.size();
        }

        static final class VH extends RecyclerView.ViewHolder {
            final View root;
            final TextView tvIdx;
            final TextView tvTitle;
            final TextView tvBadge;

            VH(View v) {
                super(v);
                root = v.findViewById(R.id.drawerRowRoot);
                tvIdx = v.findViewById(R.id.tvDrawerIdx);
                tvTitle = v.findViewById(R.id.tvDrawerTitle);
                tvBadge = v.findViewById(R.id.tvDrawerBadge);
            }
        }
    }
}
