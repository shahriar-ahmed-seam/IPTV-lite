package com.lean.tarango.mobile;

import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;

import com.lean.tarango.mobile.core.Channel;
import com.lean.tarango.mobile.core.Favorites;
import com.lean.tarango.mobile.core.Guide;
import com.lean.tarango.mobile.core.LogoCache;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * High-performance DiffUtil RecyclerView adapter for sleek dark-glass channel cards.
 * Preserves scroll position seamlessly during incremental background refreshes.
 */
public final class ChannelAdapter extends RecyclerView.Adapter<ChannelAdapter.Holder> {

    public interface Callbacks {
        void onChannelClicked(Channel channel, int position);
        void onFavoriteToggled(Channel channel, int position);
    }

    private final LogoCache logoCache;
    private final Favorites favorites;
    private final Callbacks callbacks;
    private final List<Channel> items = new ArrayList<>();
    private boolean isGlobalMode = false;

    public ChannelAdapter(LogoCache logoCache, Favorites favorites, Callbacks callbacks) {
        this.logoCache = logoCache;
        this.favorites = favorites;
        this.callbacks = callbacks;
        setHasStableIds(true);
    }

    public void setGlobalMode(boolean global) {
        this.isGlobalMode = global;
    }

    public void submitList(List<Channel> next) {
        final List<Channel> oldList = new ArrayList<>(items);
        final List<Channel> newList = next != null ? new ArrayList<>(next) : new ArrayList<Channel>();

        DiffUtil.DiffResult diff = DiffUtil.calculateDiff(new DiffUtil.Callback() {
            @Override
            public int getOldListSize() { return oldList.size(); }

            @Override
            public int getNewListSize() { return newList.size(); }

            @Override
            public boolean areItemsTheSame(int oldPos, int newPos) {
                return oldList.get(oldPos).url.equals(newList.get(newPos).url);
            }

            @Override
            public boolean areContentsTheSame(int oldPos, int newPos) {
                Channel a = oldList.get(oldPos);
                Channel b = newList.get(newPos);
                return oldPos == newPos
                    && a.title.equals(b.title)
                    && Objects.equals(a.logo, b.logo)
                    && a.country.equals(b.country);
            }
        }, false);

        items.clear();
        items.addAll(newList);
        diff.dispatchUpdatesTo(this);
    }

    public List<Channel> getItems() {
        return new ArrayList<>(items);
    }

    @Override
    public long getItemId(int position) {
        return items.get(position).url.hashCode();
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_channel_card, parent, false);
        return new Holder(v);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder h, int position) {
        Channel ch = items.get(position);
        h.tvIndex.setText(Guide.digits(position + 1));

        if (isGlobalMode && !ch.country.isEmpty()) {
            h.tvCountryBadge.setVisibility(View.VISIBLE);
            h.tvCountryBadge.setText(ch.country);
        } else {
            h.tvCountryBadge.setVisibility(View.GONE);
        }

        Guide.DisplayInfo di = Guide.parseDisplay(ch.title);
        h.tvTitle.setText(di.cleanTitle);
        if (!di.quality.isEmpty()) {
            h.tvQualityBadge.setVisibility(View.VISIBLE);
            h.tvQualityBadge.setText(di.quality);
        } else {
            h.tvQualityBadge.setVisibility(View.GONE);
        }

        boolean isFav = favorites.isFavorite(ch.url);
        h.btnFav.setImageResource(isFav ? R.drawable.ic_star_filled : R.drawable.ic_star_outline);
        int starColor = ContextCompat.getColor(
            h.itemView.getContext(),
            isFav ? R.color.star_gold : R.color.star_muted
        );
        h.btnFav.setImageTintList(ColorStateList.valueOf(starColor));

        int accentColor = ContextCompat.getColor(
            h.itemView.getContext(),
            isGlobalMode ? R.color.accent_global : R.color.accent_local
        );
        h.tvMonogram.setTextColor(accentColor);
        h.tvMonogram.setText(Guide.initials(di.cleanTitle));

        String logoUrl = ch.logo;
        h.boundLogoUrl = logoUrl;
        if (logoUrl != null && !logoUrl.isEmpty()) {
            Bitmap mem = logoCache.peekMemory(logoUrl);
            if (mem != null) {
                h.ivLogo.setImageBitmap(mem);
                h.ivLogo.setVisibility(View.VISIBLE);
                h.tvMonogram.setVisibility(View.GONE);
            } else {
                h.ivLogo.setImageDrawable(null);
                h.ivLogo.setVisibility(View.GONE);
                h.tvMonogram.setVisibility(View.VISIBLE);
                logoCache.load(logoUrl, (loadedUrl, bmp) -> {
                    if (bmp != null && loadedUrl.equals(h.boundLogoUrl)) {
                        h.ivLogo.setImageBitmap(bmp);
                        h.ivLogo.setVisibility(View.VISIBLE);
                        h.tvMonogram.setVisibility(View.GONE);
                    }
                });
            }
        } else {
            h.ivLogo.setImageDrawable(null);
            h.ivLogo.setVisibility(View.GONE);
            h.tvMonogram.setVisibility(View.VISIBLE);
        }

        h.itemView.setOnClickListener(v -> {
            int pos = h.getBindingAdapterPosition();
            if (pos != RecyclerView.NO_POSITION && pos < items.size()) {
                callbacks.onChannelClicked(items.get(pos), pos);
            }
        });

        h.btnFav.setOnClickListener(v -> {
            int pos = h.getBindingAdapterPosition();
            if (pos != RecyclerView.NO_POSITION && pos < items.size()) {
                callbacks.onFavoriteToggled(items.get(pos), pos);
                notifyItemChanged(pos);
            }
        });
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final TextView tvIndex;
        final TextView tvCountryBadge;
        final ImageButton btnFav;
        final ImageView ivLogo;
        final TextView tvMonogram;
        final TextView tvTitle;
        final TextView tvQualityBadge;
        String boundLogoUrl;

        Holder(View v) {
            super(v);
            tvIndex = v.findViewById(R.id.tvIndex);
            tvCountryBadge = v.findViewById(R.id.tvCountryBadge);
            btnFav = v.findViewById(R.id.btnFav);
            ivLogo = v.findViewById(R.id.ivLogo);
            tvMonogram = v.findViewById(R.id.tvMonogram);
            tvTitle = v.findViewById(R.id.tvTitle);
            tvQualityBadge = v.findViewById(R.id.tvQualityBadge);
        }
    }
}
