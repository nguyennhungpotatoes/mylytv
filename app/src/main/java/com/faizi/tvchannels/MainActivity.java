package com.faizi.tvchannels;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.util.StateSet;
import android.os.Environment;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class MainActivity extends Activity {

    private final List<Channel> all = new ArrayList<>();
    private final List<Channel> shown = new ArrayList<>();
    private final List<String> categories = new ArrayList<>();

    private ChannelStatus status;
    private ArrayAdapter<Channel> adapter;
    private LinearLayout tabsRow;
    private String current = "All";
    private ExecutorService probePool;
    private PlaylistUpdater playlistUpdater;
    private ScheduledExecutorService periodicChecker;
    private Handler uiHandler;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TlsSetup.install(this);
        status = new ChannelStatus(this);
        uiHandler = new Handler();
        playlistUpdater = new PlaylistUpdater(this);

        // Setup update listener
        playlistUpdater.setUpdateListener(new PlaylistUpdater.UpdateListener() {
            @Override
            public void onUpdateStart() {
                uiHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        setTitle("NDV TV — đang cập nhật kênh…");
                    }
                });
            }

            @Override
            public void onUpdateSuccess(final int channelCount, final String timestamp) {
                uiHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        // Reload danh sách kênh mới
                        reloadChannelsFromCache();
                        Toast.makeText(MainActivity.this,
                            "Đã cập nhật " + channelCount + " kênh",
                            Toast.LENGTH_SHORT).show();
                        setTitle("NDV TV");
                    }
                });
            }

            @Override
            public void onUpdateFail(final String error) {
                uiHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        Toast.makeText(MainActivity.this,
                            "Lỗi cập nhật: " + error + "\nDùng danh sách đã lưu",
                            Toast.LENGTH_LONG).show();
                        setTitle("NDV TV");
                    }
                });
            }
        });

        loadChannels();
        buildCategories();

        // Khởi động cập nhật nền nếu cần (không chặn UI)
        if (playlistUpdater.shouldUpdate()) {
            playlistUpdater.startUpdate(false);
        }

        // Lịch kiểm tra định kỳ mỗi 6 giờ
        periodicChecker = Executors.newSingleThreadScheduledExecutor();
        periodicChecker.scheduleAtFixedRate(new Runnable() {
            @Override
            public void run() {
                if (playlistUpdater.shouldUpdate()) {
                    playlistUpdater.startUpdate(false);
                }
            }
        }, 6, 6, TimeUnit.HOURS);

        LinearLayout rootV = new LinearLayout(this);
        rootV.setOrientation(LinearLayout.VERTICAL);
        rootV.setBackgroundColor(0xFF0E0E0E);

        // --- Tab bar ---
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        tabsRow = new LinearLayout(this);
        tabsRow.setOrientation(LinearLayout.HORIZONTAL);
        tabsRow.setPadding(8, 10, 8, 10);
        hs.addView(tabsRow);
        rootV.addView(hs, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        buildTabs();

        // --- Channel list ---
        ListView list = new ListView(this);
        list.setBackgroundColor(0xFF0E0E0E);
        list.setCacheColorHint(0xFF0E0E0E);
        list.setDivider(new android.graphics.drawable.ColorDrawable(0xFF1C1C1C));
        list.setDividerHeight(1);
        list.setSelector(new android.graphics.drawable.ColorDrawable(0xFF2B6FFF));
        adapter = new ArrayAdapter<Channel>(this, android.R.layout.simple_list_item_1, shown) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TextView tv = (TextView) super.getView(position, convertView, parent);
                tv.setTextColor(Color.WHITE);
                tv.setTextSize(20);
                tv.setPadding(48, 26, 48, 26);
                return tv;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int pos, long id) {
                Channel c = shown.get(pos);
                Intent i = new Intent(MainActivity.this, PlayerActivity.class);
                i.putExtra(PlayerActivity.EXTRA_URL, c.url);
                i.putExtra(PlayerActivity.EXTRA_NAME, c.name);
                startActivity(i);
            }
        });
        rootV.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(rootV);
        refilter();
        // Start focus on the tab bar so the remote's Left/Right switch categories immediately.
        if (tabsRow.getChildCount() > 0) tabsRow.getChildAt(0).requestFocus();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        // Menu: cập nhật kênh hoặc chuyển chế độ
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            showUpdateMenu();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private void showUpdateMenu() {
        final String[] options = {
            "Cập nhật kênh ngay",
            "Chuyển: " + (playlistUpdater.getCurrentMode().equals("android44") ? "Chỉ HTTP" : "Tự động"),
            "Thông tin cập nhật"
        };

        android.app.AlertDialog.Builder builder = new android.app.AlertDialog.Builder(this);
        builder.setTitle("Cập nhật danh sách kênh");
        builder.setItems(options, new android.content.DialogInterface.OnClickListener() {
            @Override
            public void onClick(android.content.DialogInterface dialog, int which) {
                switch (which) {
                    case 0:  // Cập nhật ngay
                        playlistUpdater.startUpdate(true);
                        Toast.makeText(MainActivity.this, "Đang cập nhật…", Toast.LENGTH_SHORT).show();
                        break;
                    case 1:  // Chuyển chế độ
                        playlistUpdater.switchMode();
                        String newMode = playlistUpdater.getCurrentMode();
                        Toast.makeText(MainActivity.this,
                            "Chuyển sang " + (newMode.equals("android44") ? "Tự động (android44)" : "Chỉ HTTP"),
                            Toast.LENGTH_SHORT).show();
                        break;
                    case 2:  // Thông tin
                        Toast.makeText(MainActivity.this, playlistUpdater.getLastUpdateInfo(), Toast.LENGTH_LONG).show();
                        break;
                }
            }
        });
        builder.show();
    }

    @Override
    protected void onStart() {
        super.onStart();
        // Re-check anything still unknown. Runs on return from the player too.
        if (adapter != null) refilter();
        startProbing();
    }

    @Override
    protected void onStop() {
        super.onStop();
        // CRITICAL: stop probing while a channel plays, so dozens of background
        // HTTPS requests don't starve the stream of the little bandwidth there is.
        if (probePool != null) {
            probePool.shutdownNow();
            probePool = null;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Pick up channels that just failed during playback.
        if (adapter != null) refilter();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (probePool != null) probePool.shutdownNow();
        if (periodicChecker != null) periodicChecker.shutdown();
        if (playlistUpdater != null) playlistUpdater.shutdown();
    }

    // ---- data ----

    private void loadChannels() {
        // Ưu tiên 1: cache từ PlaylistUpdater
        File cacheFile = playlistUpdater.getCacheOrAssets();
        if (cacheFile != null && cacheFile.exists()) {
            try {
                FileInputStream in = new FileInputStream(cacheFile);
                all.addAll(M3uParser.parse(new BufferedReader(new InputStreamReader(in, "UTF-8"))));
                in.close();
                return;
            } catch (Exception ignored) {
            }
        }

        // Ưu tiên 2: assets fallback
        try {
            InputStream in = getAssets().open("channels.m3u");
            all.addAll(M3uParser.parse(new BufferedReader(new InputStreamReader(in, "UTF-8"))));
            in.close();
        } catch (Exception ignored) {
        }

        // Ưu tiên 3: external storage (giữ lại cho tương thích)
        File ext = Environment.getExternalStorageDirectory();
        for (String f : new String[]{"cartoons.m3u", "pakistan.m3u"}) {
            File file = new File(ext, f);
            if (file.exists()) {
                try {
                    FileInputStream in = new FileInputStream(file);
                    all.addAll(M3uParser.parse(new BufferedReader(new InputStreamReader(in, "UTF-8"))));
                    in.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private void reloadChannelsFromCache() {
        // Reload mà không làm gián đoạn kênh đang xem
        String currentUrl = null;
        if (shown.size() > 0 && adapter.getCount() > 0) {
            // Lưu URL kênh đầu tiên hoặc kênh đang chọn (nếu có)
            currentUrl = shown.get(0).url;
        }

        all.clear();
        loadChannels();
        buildCategories();
        refilter();
        buildTabs();

        // Giữ nguyên category hiện tại nếu vẫn tồn tại
        if (!categories.contains(current)) {
            current = "All";
        }
        selectCategory(current);
    }

    private void buildCategories() {
        LinkedHashSet<String> set = new LinkedHashSet<>();
        for (Channel c : all) set.add(c.category);
        List<String> sorted = new ArrayList<>(set);
        Collections.sort(sorted);
        categories.clear();
        categories.add("All");
        categories.addAll(sorted);
    }

    // ---- UI ----

    private void buildTabs() {
        tabsRow.removeAllViews();
        for (final String cat : categories) {
            final TextView tab = new TextView(this);
            tab.setText(cat);
            tab.setTextSize(17);
            tab.setPadding(36, 18, 36, 18);
            tab.setFocusable(true);
            tab.setFocusableInTouchMode(true);
            tab.setBackgroundDrawable(tabBackground());
            tab.setSelected(cat.equals(current));
            tab.setTextColor(cat.equals(current) ? 0xFFFFFFFF : 0xFFB0B0B0);
            tab.setTypeface(null, cat.equals(current) ? Typeface.BOLD : Typeface.NORMAL);
            // Switch category as soon as the tab is highlighted with the D-pad.
            tab.setOnFocusChangeListener(new View.OnFocusChangeListener() {
                @Override public void onFocusChange(View v, boolean hasFocus) {
                    if (hasFocus) selectCategory(cat);
                }
            });
            tab.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { selectCategory(cat); }
            });
            tabsRow.addView(tab);
        }
    }

    private void selectCategory(String cat) {
        boolean changed = !cat.equals(current);
        current = cat;
        for (int i = 0; i < tabsRow.getChildCount(); i++) {
            TextView t = (TextView) tabsRow.getChildAt(i);
            boolean sel = t.getText().toString().equals(current);
            t.setSelected(sel);
            t.setTextColor(sel ? 0xFFFFFFFF : 0xFFB0B0B0);
            t.setTypeface(null, sel ? Typeface.BOLD : Typeface.NORMAL);
        }
        if (changed) refilter();
    }

    /** focused = bright blue, selected = dark blue, otherwise transparent. */
    private StateListDrawable tabBackground() {
        StateListDrawable d = new StateListDrawable();
        d.addState(new int[]{android.R.attr.state_focused}, new ColorDrawable(0xFF2B6FFF));
        d.addState(new int[]{android.R.attr.state_selected}, new ColorDrawable(0xFF14346A));
        d.addState(StateSet.WILD_CARD, new ColorDrawable(0x00000000));
        return d;
    }

    private void refilter() {
        shown.clear();
        for (Channel c : all) {
            if (!current.equals("All") && !c.category.equals(current)) continue;
            if (status.get(c.url) == ChannelStatus.BAD) continue;   // hide known-dead
            shown.add(c);
        }
        adapter.notifyDataSetChanged();
    }

    // ---- background liveness probe ----

    private void startProbing() {
        if (probePool != null && !probePool.isShutdown()) return;   // already running

        final List<Channel> todo = new ArrayList<>();
        for (Channel c : all) {
            if (status.get(c.url) == ChannelStatus.UNKNOWN) todo.add(c);
        }
        if (todo.isEmpty()) { setTitle("NDV TV"); return; }

        final AtomicInteger remaining = new AtomicInteger(todo.size());
        setTitle("NDV TV  —  checking " + remaining.get() + "…");
        // Only 2 threads: gentle on a weak link and on 512 MB of RAM.
        probePool = Executors.newFixedThreadPool(2);
        for (final Channel c : todo) {
            probePool.submit(new Runnable() {
                @Override public void run() {
                    final int st = Reachability.check(c.url);   // OK / BAD / UNKNOWN
                    if (st != ChannelStatus.UNKNOWN) status.set(c.url, st);
                    final int left = remaining.decrementAndGet();
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (st == ChannelStatus.BAD) refilter();   // drop only the truly dead
                            setTitle(left > 0 ? "NDV TV  —  checking " + left + "…" : "NDV TV");
                        }
                    });
                }
            });
        }
    }
}
