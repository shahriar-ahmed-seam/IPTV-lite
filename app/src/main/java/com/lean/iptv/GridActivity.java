package com.lean.iptv;

import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.*;
import java.util.*;

public class GridActivity extends AppCompatActivity {
    private final ChannelRepository repo = ChannelRepository.get();
    private Favorites favorites;
    private RecyclerView grid;
    private LinearLayout side;
    private EditText search;
    private TextView status, summary;
    private GridAdapter tiles;
    private List<Channel> rows = Collections.emptyList();
    private String tab = Guide.ALL, query = "";
    private boolean recovery, offline;
    private final Runnable connectionCheck = new Runnable() {
        @Override public void run() {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager)
                    getSystemService(CONNECTIVITY_SERVICE);
            android.net.NetworkInfo info = cm != null ? cm.getActiveNetworkInfo() : null;
            boolean lost = info == null || !info.isConnected();
            offline = lost;
            repo.onConnectivityTick(GridActivity.this, lost);
            render();
            summary.postDelayed(this, 10000);
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_grid);
        favorites = Favorites.get(this);
        grid = findViewById(R.id.grid);
        side = findViewById(R.id.categoryBar);
        status = findViewById(R.id.statusText);
        summary = findViewById(R.id.summary);
        findViewById(R.id.more).setOnClickListener(v -> options());
        for (String category : Guide.TABS) {
            TextView button = (TextView) getLayoutInflater().inflate(R.layout.category_item, side, false);
            button.setText(category);
            button.setSelected(category.equals(tab));
            button.setOnClickListener(v -> select(category, false));
            side.addView(button);
        }
        setupSearch();
        int width = getResources().getConfiguration().screenWidthDp;
        grid.setLayoutManager(new GridLayoutManager(this, Math.max(2, Math.min(5, (width-128)/160))));
        grid.setItemAnimator(null);
        tiles = new GridAdapter((pos, channel) -> {
            repo.setPlaybackActive(true);
            repo.playing = new ArrayList<>(rows);
            startActivity(new Intent(this, PlayerActivity.class)
                    .putExtra(PlayerActivity.EXTRA_CATEGORY, tab)
                    .putExtra(PlayerActivity.EXTRA_INDEX, pos));
        });
        tiles.setFavorites(favorites);
        tiles.setStarListener((pos, channel, fav) -> {
            if (fav) favorites.remove(channel.url);
            else favorites.add(channel);
            Toast.makeText(this, fav ? "পছন্দ থেকে সরানো হয়েছে" : "পছন্দে যোগ হয়েছে", Toast.LENGTH_SHORT).show();
            render();
        });
        grid.setAdapter(tiles);
    }

    @Override protected void onStart() {
        super.onStart();
        repo.setPlaybackActive(false);
        repo.start(this, this::render, false);
        connectionCheck.run();
    }

    @Override protected void onStop() {
        summary.removeCallbacks(connectionCheck);
        repo.stop();
        super.onStop();
    }

    private void reload() {
        repo.manualRefresh(this, this::render);
    }

    private void setupSearch() {
        search = findViewById(R.id.search);
        View clear = findViewById(R.id.clearSearch);
        clear.setOnClickListener(v -> {
            search.setText("");
            search.requestFocus();
        });
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable text) {
                clear.setVisibility(text.length() == 0 ? View.GONE : View.VISIBLE);
                query = Guide.searchKey(text.toString());
                for (int i = 0; i < side.getChildCount(); i++)
                    side.getChildAt(i).setSelected(Guide.TABS.get(i).equals(query.isEmpty() ? tab : Guide.ALL));
                render();
                grid.scrollToPosition(0);
            }
        });
        search.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH && action != EditorInfo.IME_NULL) return false;
            hideKeyboard();
            grid.post(() -> {
                RecyclerView.ViewHolder first = grid.findViewHolderForAdapterPosition(0);
                if (first != null) first.itemView.requestFocus();
            });
            return true;
        });
    }

    private void hideKeyboard() {
        InputMethodManager input = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        input.hideSoftInputFromWindow(search.getWindowToken(), 0);
    }

    private void select(String category, boolean unverified) {
        tab = category;
        recovery = unverified;
        hideKeyboard();
        if (search.length() > 0) search.setText("");
        for (int i = 0; i < side.getChildCount(); i++)
            side.getChildAt(i).setSelected(Guide.TABS.get(i).equals(tab));
        repo.prioritize(tab);
        render();
        grid.scrollToPosition(0);
    }

    private void render() {
        String scope = query.isEmpty() ? tab : Guide.ALL;
        List<Channel> next = repo.visible(scope, query, recovery, favorites);

        // Preserve D-pad focus across incremental insertions and removals.
        String focusedUrl = null;
        int focusedPos = RecyclerView.NO_POSITION;
        boolean gridHadFocus = grid.hasFocus();
        if (gridHadFocus) {
            View focusedChild = grid.getFocusedChild();
            if (focusedChild != null) {
                focusedPos = grid.getChildAdapterPosition(focusedChild);
                if (focusedPos >= 0 && focusedPos < rows.size()) {
                    focusedUrl = rows.get(focusedPos).url;
                }
            }
        }

        rows = next;
        tiles.setData(rows);

        if (gridHadFocus && !rows.isEmpty() && focusedUrl != null) {
            int targetPos = -1;
            for (int i = 0; i < rows.size(); i++) {
                if (focusedUrl.equals(rows.get(i).url)) {
                    targetPos = i;
                    break;
                }
            }
            if (targetPos < 0) {
                targetPos = Math.max(0, Math.min(focusedPos, rows.size() - 1));
            }
            final int restorePos = targetPos;
            grid.post(() -> {
                if (!grid.hasFocus()) {
                    RecyclerView.ViewHolder vh = grid.findViewHolderForAdapterPosition(restorePos);
                    if (vh != null) vh.itemView.requestFocus();
                }
            });
        }

        String label = recovery ? "যাচাই হয়নি" : query.isEmpty() ? tab : "খোঁজের ফল";
        summary.setText(label + "  ·  " + Guide.digits(rows.size()) + "টি"
                + (offline ? "  ইন্টারনেট নেই" : repo.scanning() ? "  যাচাই চলছে…" : ""));
        grid.setVisibility(rows.isEmpty() ? View.GONE : View.VISIBLE);
        status.setVisibility(rows.isEmpty() ? View.VISIBLE : View.GONE);
        if (!rows.isEmpty()) return;
        if (!query.isEmpty()) {
            status.setText("এই নামে কোনো চ্যানেল পাওয়া যায়নি।");
        } else if (tab.equals(Guide.FAV) && favorites.isEmpty()) {
            status.setText("পছন্দের চ্যানেল রাখতে তারায় চাপুন\nঅথবা রিমোটের OK চেপে রাখুন।");
        } else if (recovery) {
            status.setText("যাচাই বাকি নেই। ফিরে যেতে ব্যাক চাপুন।");
        } else if (offline) {
            status.setText("ইন্টারনেট নেই। সংযোগ ফিরলে আবার খোঁজা হবে।");
        } else if (repo.scanning()) {
            status.setText("চ্যানেল খোঁজা হচ্ছে…\n" + Guide.digits(repo.progress()) + "টি যাচাই হয়েছে।\nযাচাই বাকি আছে এমন লিংক দেখতে ‘আরও’ চাপুন।");
        } else {
            status.setText("এখানে এখন কোনো চ্যানেল পাওয়া যায়নি।\nইন্টারনেট দেখে ‘আরও’ থেকে আবার চেষ্টা করুন।");
        }
    }

    private void options() {
        String[] actions = {"আবার যাচাই করুন", "যাচাই হয়নি এমন লিংক দেখুন", "নিজের তালিকা"};
        new AlertDialog.Builder(this).setItems(actions, (dialog, item) -> {
            switch (item) {
                case 0: reload(); break;
                case 1: select(Guide.ALL, true); break;
                case 2: showManageSourcesDialog(); break;
            }
        }).show();
    }

    @Override public void onBackPressed() {
        if (search.length() > 0) search.setText("");
        else if (!tab.equals(Guide.ALL) || recovery) select(Guide.ALL, false);
        else super.onBackPressed();
    }

    private void showManageSourcesDialog() {
        View content = getLayoutInflater().inflate(R.layout.dialog_add_source, null);
        final EditText nameIn = content.findViewById(R.id.inputName);
        final EditText urlIn = content.findViewById(R.id.inputUrl);
        final android.widget.LinearLayout listBox = content.findViewById(R.id.customList);
        final TextView empty = content.findViewById(R.id.emptyCustom);

        final CustomSources cs = CustomSources.get(this);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);
        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("নিজের তালিকা")
                .setView(scroll)
                .setPositiveButton("যোগ করুন", null) // overridden below to avoid auto-dismiss
                .setNegativeButton("বন্ধ করুন", null)
                .create();

        // Populates the list of existing custom sources with delete buttons.
        final Runnable[] refreshList = new Runnable[1];
        refreshList[0] = () -> {
            listBox.removeAllViews();
            java.util.List<String[]> entries = cs.entries();
            empty.setVisibility(entries.isEmpty() ? View.VISIBLE : View.GONE);
            for (String[] e : entries) {
                final String name = e[0];
                final String url = e[1];
                View row = getLayoutInflater().inflate(R.layout.custom_source_row, listBox, false);
                ((TextView) row.findViewById(R.id.rowName)).setText(name);
                row.findViewById(R.id.rowDelete).setOnClickListener(v -> {
                    cs.remove(url);
                    repo.onCustomSourceRemoved(this, url);
                    reload();
                    refreshList[0].run();
                    Toast.makeText(this, "মুছে ফেলা হয়েছে " + name, Toast.LENGTH_SHORT).show();
                });
                listBox.addView(row);
            }
        };
        refreshList[0].run();

        dialog.setOnShowListener(d -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String name = nameIn.getText().toString().trim();
                String url = urlIn.getText().toString().trim();
                if (url.isEmpty() || !(url.startsWith("http://") || url.startsWith("https://"))) {
                    Toast.makeText(this, "সঠিক লিংক দিন (http বা https)", Toast.LENGTH_SHORT).show();
                    return;
                }
                if (cs.exists(url)) {
                    Toast.makeText(this, "তালিকাটি আগে থেকেই আছে", Toast.LENGTH_SHORT).show();
                    return;
                }
                cs.add(name, url);
                reload();
                refreshList[0].run();
                nameIn.setText("");
                urlIn.setText("");
                Toast.makeText(this, "তালিকা যোগ হয়েছে", Toast.LENGTH_SHORT).show();
            });
        });

        dialog.show();
    }
}
