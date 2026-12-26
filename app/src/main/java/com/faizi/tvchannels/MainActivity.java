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
import android.widget.ImageView;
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
import java.util.Calendar;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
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
    private TextView clockView;
    private TextView countdownView;

    private final Runnable clockTick = new Runnable() {
        @Override public void run() {
            if (clockView == null || countdownView == null) return;
            Calendar now = Calendar.getInstance();
            clockView.setText(formatClock(now));
            countdownView.setText(formatCountdown(now));
            uiHandler.postDelayed(this, 60000);
        }
    };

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
                    @Override public void run() {
                        Toast.makeText(MainActivity.this, "Đang tải playlist…", Toast.LENGTH_SHORT).show();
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
                        setTitle("MyLy TV");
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
                        setTitle("MyLy TV");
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

        // --- Header: logo + tên app (trái), giờ + ngày âm (phải) ---
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dip(20), dip(14), dip(20), dip(14));
        header.setBackgroundColor(0xFF161616);

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_myly_logo);
        LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(dip(34), dip(34));
        logoLp.rightMargin = dip(12);
        header.addView(logo, logoLp);

        TextView appName = new TextView(this);
        appName.setText("MyLy TV");
        appName.setTextColor(Color.WHITE);
        appName.setTextSize(22);
        appName.setTypeface(null, Typeface.BOLD);
        header.addView(appName);

        clockView = new TextView(this);
        clockView.setTextColor(0xFFB0B0B0);
        clockView.setTextSize(15);
        clockView.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        clockView.setSingleLine(true);
        clockView.setText(formatClock(Calendar.getInstance()));
        header.addView(clockView, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        rootV.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        countdownView = new TextView(this);
        countdownView.setTextColor(0xFFE7D9A5);
        countdownView.setTextSize(14);
        countdownView.setGravity(Gravity.CENTER);
        countdownView.setSingleLine(true);
        countdownView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        countdownView.setPadding(dip(10), dip(4), dip(10), dip(4));
        countdownView.setText(formatCountdown(Calendar.getInstance()));
        rootV.addView(countdownView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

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
        final ListView list = new ListView(this);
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
        // Focus thẳng vào item đầu của danh sách; thanh nhóm không nhận focus mặc định.
        list.post(new Runnable() {
            @Override public void run() {
                list.setSelection(0);
                list.requestFocus();
            }
        });
        uiHandler.post(clockTick);
    }

    private String formatClock(Calendar cal) {
        int day = cal.get(Calendar.DAY_OF_MONTH);
        int month = cal.get(Calendar.MONTH) + 1;
        int year = cal.get(Calendar.YEAR);
        String solar = String.format(Locale.US, "%02d:%02d · %02d/%02d/%d",
                cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), day, month, year);
        int[] lunar = LunarDate.convertSolar2Lunar(day, month, year, 7);
        String lunarText = lunar[0] + "/" + lunar[1] + (lunar[3] == 1 ? "N" : "");
        return solar + " (" + lunarText + " ÂL)";
    }

    private String formatCountdown(Calendar today) {
        Calendar date = (Calendar) today.clone();
        date.set(Calendar.HOUR_OF_DAY, 0);
        date.set(Calendar.MINUTE, 0);
        date.set(Calendar.SECOND, 0);
        date.set(Calendar.MILLISECOND, 0);
        int day = date.get(Calendar.DAY_OF_MONTH);
        int month = date.get(Calendar.MONTH) + 1;
        int year = date.get(Calendar.YEAR);
        int[] lunar = LunarDate.convertSolar2Lunar(day, month, year, 7);

        String todayEvents = getTodayEvents(day, month, lunar);
        if (todayEvents.length() > 0) return "Hôm nay: " + todayEvents;

        int untilLunarMark = daysUntilLunarMark(date, lunar);
        int untilSolarEvent = daysUntilSolarEvent(date);
        int untilTet = daysUntilTet(date, lunar);

        return "Mùng 1/Rằm: " + untilLunarMark + " ngày"
                + " • Lễ: " + untilSolarEvent + " ngày đến " + solarEventName(date, untilSolarEvent)
                + " • Tết ÂL: " + untilTet + " ngày";
    }

    private String getTodayEvents(int solarDay, int solarMonth, int[] lunar) {
        List<String> events = new ArrayList<>();
        if (lunar[0] == 1) events.add("Mùng 1 ÂL");
        else if (lunar[0] == 15) events.add("Rằm");
        if (solarDay == 1 && solarMonth == 1) events.add("Tết Dương lịch");
        if (solarDay == 30 && solarMonth == 4) events.add("30/4");
        if (solarDay == 2 && solarMonth == 9) events.add("2/9");
        if (lunar[0] == 1 && lunar[1] == 1) events.add("Tết Nguyên đán");
        if (events.isEmpty()) return "";
        StringBuilder text = new StringBuilder();
        for (String event : events) {
            if (text.length() > 0) text.append(" • ");
            text.append(event);
        }
        return text.toString();
    }

    private int daysUntilLunarMark(Calendar date, int[] lunar) {
        int best = Integer.MAX_VALUE;
        int remaining = lunar[0] <= 15 ? 15 - lunar[0] : 0;
        if (remaining > 0) best = remaining;
        for (int offset = 1; offset <= 31; offset++) {
            Calendar candidate = (Calendar) date.clone();
            candidate.add(Calendar.DAY_OF_YEAR, offset);
            int[] next = LunarDate.convertSolar2Lunar(candidate.get(Calendar.DAY_OF_MONTH),
                    candidate.get(Calendar.MONTH) + 1, candidate.get(Calendar.YEAR), 7);
            if (next[0] == 1 || next[0] == 15) {
                best = Math.min(best, offset);
                break;
            }
        }
        return best == Integer.MAX_VALUE ? 1 : best;
    }

    private int daysUntilTet(Calendar date, int[] lunar) {
        if (lunar[0] == 1 && lunar[1] == 1) return 0;
        for (int offset = 1; offset <= 370; offset++) {
            Calendar candidate = (Calendar) date.clone();
            candidate.add(Calendar.DAY_OF_YEAR, offset);
            int[] next = LunarDate.convertSolar2Lunar(candidate.get(Calendar.DAY_OF_MONTH),
                    candidate.get(Calendar.MONTH) + 1, candidate.get(Calendar.YEAR), 7);
            if (next[0] == 1 && next[1] == 1) return offset;
        }
        return 365;
    }

    private int daysUntilSolarEvent(Calendar date) {
        int best = Integer.MAX_VALUE;
        for (int offset = 1; offset <= 370; offset++) {
            Calendar candidate = (Calendar) date.clone();
            candidate.add(Calendar.DAY_OF_YEAR, offset);
            int d = candidate.get(Calendar.DAY_OF_MONTH);
            int m = candidate.get(Calendar.MONTH) + 1;
            if ((d == 1 && m == 1) || (d == 30 && m == 4) || (d == 2 && m == 9)) {
                best = offset;
                break;
            }
        }
        return best == Integer.MAX_VALUE ? 365 : best;
    }

    private String solarEventName(Calendar date, int days) {
        Calendar target = (Calendar) date.clone();
        target.add(Calendar.DAY_OF_YEAR, days);
        int d = target.get(Calendar.DAY_OF_MONTH);
        int m = target.get(Calendar.MONTH) + 1;
        if (d == 1 && m == 1) return "Tết Dương lịch";
        if (d == 30 && m == 4) return "30/4";
        return "2/9";
    }

    private int dip(int dp) {
        return (int) (getResources().getDisplayMetrics().density * dp + 0.5f);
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
        uiHandler.removeCallbacks(clockTick);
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
        String previousCategory = current;
        all.clear();
        loadChannels();
        buildCategories();
        buildTabs();
        if (!categories.contains(previousCategory)) previousCategory = "All";
        current = previousCategory;
        selectCategory(previousCategory);
        refilter();
    }

    private void buildCategories() {
        LinkedHashSet<String> set = new LinkedHashSet<>();
        for (Channel c : all) set.add(c.category);
        categories.clear();
        categories.add("All");
        categories.addAll(set);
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
        if (todo.isEmpty()) return;

        final AtomicInteger remaining = new AtomicInteger(todo.size());
        // Only 2 threads: gentle on a weak link and on 512 MB of RAM.
        probePool = Executors.newFixedThreadPool(2);
        for (final Channel c : todo) {
            probePool.submit(new Runnable() {
                @Override public void run() {
                    final int st = Reachability.check(c.url);   // OK / BAD / UNKNOWN
                    if (st != ChannelStatus.UNKNOWN) status.set(c.url, st);
                    remaining.decrementAndGet();
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (st == ChannelStatus.BAD) refilter();   // drop only the truly dead
                        }
                    });
                }
            });
        }
    }
}
