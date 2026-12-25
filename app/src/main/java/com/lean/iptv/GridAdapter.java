package com.lean.iptv;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Grid of channel tiles. Uses DiffUtil for incremental updates without full redraws or focus loss. */
public class GridAdapter extends RecyclerView.Adapter<GridAdapter.VH> {

    private static final Object PAYLOAD_MINOR = "minor";

    public interface OnTileClick {
        void onClick(int position, Channel channel);
    }

    public interface OnStarClick {
        void onStar(int position, Channel channel, boolean currentlyFavorite);
    }

    private final List<Channel> data = new ArrayList<>();
    private final Set<String> favSnapshot = new HashSet<>();
    private final OnTileClick listener;
    private OnStarClick starListener;
    private Favorites favorites;

    public GridAdapter(OnTileClick listener) {
        this.listener = listener;
        setHasStableIds(true);
    }

    @Override public long getItemId(int position) {
        String url = data.get(position).url;
        long id = 17;
        for (int i = 0; i < url.length(); i++) id = id * 37 + url.charAt(i);
        return id;
    }

    public void setStarListener(OnStarClick l) {
        this.starListener = l;
    }

    public void setFavorites(Favorites f) {
        this.favorites = f;
    }

    /**
     * Incrementally updates the displayed list via DiffUtil, preserving scroll position,
     * D-pad focus, and avoiding unnecessary logo reloads or full grid redraws.
     */
    public void setData(List<Channel> channels) {
        final List<Channel> oldList = new ArrayList<>(data);
        final List<Channel> newList = new ArrayList<>(channels);
        final Set<String> oldFavs = new HashSet<>(favSnapshot);
        final Set<String> newFavs = new HashSet<>();
        if (favorites != null) {
            for (Channel c : newList) {
                if (favorites.isFavorite(c.url)) newFavs.add(c.url);
            }
        }

        if (oldList.equals(newList) && oldFavs.equals(newFavs)) {
            return;
        }

        DiffUtil.DiffResult diff = DiffUtil.calculateDiff(new DiffUtil.Callback() {
            @Override public int getOldListSize() { return oldList.size(); }
            @Override public int getNewListSize() { return newList.size(); }

            @Override public boolean areItemsTheSame(int oldPos, int newPos) {
                return oldList.get(oldPos).url.equals(newList.get(newPos).url);
            }

            @Override public boolean areContentsTheSame(int oldPos, int newPos) {
                if (oldPos != newPos) return false;
                Channel oldC = oldList.get(oldPos);
                Channel newC = newList.get(newPos);
                boolean oldFav = oldFavs.contains(oldC.url);
                boolean newFav = newFavs.contains(newC.url);
                return oldFav == newFav && oldC.equals(newC);
            }

            @Nullable @Override public Object getChangePayload(int oldPos, int newPos) {
                Channel oldC = oldList.get(oldPos);
                Channel newC = newList.get(newPos);
                if (oldC.equals(newC)) {
                    // Only tile number or favorite star changed; avoid full rebind/logo reload.
                    return PAYLOAD_MINOR;
                }
                return null;
            }
        });

        data.clear();
        data.addAll(newList);
        favSnapshot.clear();
        favSnapshot.addAll(newFavs);
        diff.dispatchUpdatesTo(this);
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.grid_item, parent, false);
        return new VH(v);
    }

    @Override
    public void onBindViewHolder(@NonNull VH h, int position, @NonNull List<Object> payloads) {
        if (!payloads.isEmpty() && payloads.contains(PAYLOAD_MINOR)) {
            Channel c = data.get(position);
            String num = Guide.digits(position + 1);
            h.fallback.setText(num);
            h.number.setText(num);
            boolean fav = favorites != null && favorites.isFavorite(c.url);
            h.star.setImageResource(fav ? R.drawable.ic_star_gold : R.drawable.ic_star_gray);
            return;
        }
        super.onBindViewHolder(h, position, payloads);
    }

    @Override
    public void onBindViewHolder(@NonNull VH h, int position) {
        Channel c = data.get(position);
        String num = Guide.digits(position + 1);
        h.fallback.setText(num);
        h.number.setText(num);
        h.name.setText(c.title);
        LogoLoader.get(h.itemView.getContext()).load(c.logo, h.logo, () -> h.logoVisible(false), () -> h.logoVisible(true));

        boolean fav = favorites != null && favorites.isFavorite(c.url);
        h.star.setImageResource(fav ? R.drawable.ic_star_gold : R.drawable.ic_star_gray);

        h.itemView.setOnClickListener(v -> {
            int p = h.getBindingAdapterPosition();
            if (p != RecyclerView.NO_POSITION && listener != null) {
                listener.onClick(p, data.get(p));
            }
        });

        // Long-press a tile to toggle its favourite (TV-friendly: no extra focus stop).
        h.itemView.setOnLongClickListener(v -> {
            int p = h.getBindingAdapterPosition();
            if (p != RecyclerView.NO_POSITION && starListener != null) {
                Channel ch = data.get(p);
                boolean isFav = favorites != null && favorites.isFavorite(ch.url);
                starListener.onStar(p, ch, isFav);
                return true;
            }
            return false;
        });

        h.star.setOnClickListener(v -> {
            int p = h.getBindingAdapterPosition();
            if (p != RecyclerView.NO_POSITION && starListener != null) {
                Channel ch = data.get(p);
                boolean isFav = favorites != null && favorites.isFavorite(ch.url);
                starListener.onStar(p, ch, isFav);
            }
        });
    }

    @Override
    public int getItemCount() {
        return data.size();
    }

    static class VH extends RecyclerView.ViewHolder {
        final ImageView logo;
        final ImageView star;
        final TextView number;
        final TextView fallback;
        final TextView name;
        void logoVisible(boolean visible) {
            fallback.setVisibility(visible ? View.GONE : View.VISIBLE);
            number.setVisibility(visible ? View.VISIBLE : View.GONE);
            logo.setVisibility(visible ? View.VISIBLE : View.GONE);
        }

        VH(View v) {
            super(v);
            logo = v.findViewById(R.id.tileLogo);
            star = v.findViewById(R.id.tileStar);
            number = v.findViewById(R.id.tileNumber);
            fallback = v.findViewById(R.id.fallback);
            name = v.findViewById(R.id.tileName);
        }
    }
}
