package com.lean.tarango.mobile.core;

import android.app.Application;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;

import java.io.File;
import java.io.IOException;

/**
 * Application singleton wiring LocalStreamProxy, LogoCache, Favorites, RecentHistory,
 * CustomSources, and independent Local + Global ChannelRepositories.
 */
public final class TarangoApp extends Application {

    private static TarangoApp instance;

    private LocalStreamProxy proxy;
    private LogoCache logoCache;
    private Favorites favorites;
    private RecentHistory recentHistory;
    private CustomSources customSources;
    private ChannelRepository localRepo;
    private ChannelRepository globalRepo;

    public static TarangoApp get() {
        return instance;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;

        File dataDir = getFilesDir();
        proxy = new LocalStreamProxy();
        try {
            proxy.start();
        } catch (IOException ignored) {
            // Will gracefully fall back to direct URL if loopback socket fails
        }

        logoCache = new LogoCache(dataDir);
        favorites = new Favorites(dataDir);
        recentHistory = new RecentHistory(dataDir);
        customSources = new CustomSources(dataDir);

        localRepo = new ChannelRepository(this, dataDir, false, favorites, recentHistory, customSources);
        globalRepo = new ChannelRepository(this, dataDir, true, favorites, recentHistory, null);

        ChannelRepository.HeaderSink sink = (url, headers) -> proxy.registerHeaders(url, headers);
        localRepo.setHeaderSink(sink);
        globalRepo.setHeaderSink(sink);

        localRepo.start();
        globalRepo.start();

        registerNetworkCallback();
    }

    public LocalStreamProxy getProxy() {
        return proxy;
    }

    public LogoCache getLogoCache() {
        return logoCache;
    }

    public Favorites getFavorites() {
        return favorites;
    }

    public RecentHistory getRecentHistory() {
        return recentHistory;
    }

    public CustomSources getCustomSources() {
        return customSources;
    }

    public ChannelRepository getLocalRepo() {
        return localRepo;
    }

    public ChannelRepository getGlobalRepo() {
        return globalRepo;
    }

    public ChannelRepository getRepo(boolean isGlobal) {
        return isGlobal ? globalRepo : localRepo;
    }

    public void setPlaybackActive(boolean playing) {
        if (localRepo != null) localRepo.setPlaybackActive(playing);
        if (globalRepo != null) globalRepo.setPlaybackActive(playing);
    }

    private void registerNetworkCallback() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return;
            NetworkRequest req = new NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build();
            cm.registerNetworkCallback(req, new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    if (localRepo != null) localRepo.onNetworkAvailable();
                    if (globalRepo != null) globalRepo.onNetworkAvailable();
                }

                @Override
                public void onLost(Network network) {
                    if (localRepo != null && !localRepo.isNetworkOnline()) {
                        localRepo.onNetworkLost();
                    }
                    if (globalRepo != null && !globalRepo.isNetworkOnline()) {
                        globalRepo.onNetworkLost();
                    }
                }
            });
        } catch (Exception ignored) {}
    }
}
