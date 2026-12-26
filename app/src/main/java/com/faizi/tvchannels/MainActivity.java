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

    private static final int REQUEST_PLAYER = 2001;
    public static final String EXTRA_RETURN_INDEX = "return_index";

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
    private HorizontalScrollView categoryScroll;
    private ListView channelList;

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
        rootV.setBackgroundDrawable(createMainBackground());

        // --- Header: compact single row with title, countdown pill, and clock ---
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dip(20), dip(10), dip(20), dip(10));
        header.setBackgroundColor(0xFF17121E);

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_myly_logo);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        logo.setPadding(0, 0, 0, 0);
        logo.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(dip(50), dip(50));
        logoLp.rightMargin = dip(11);
        header.addView(logo, logoLp);

        TextView appName = new TextView(this);
        appName.setText("MyLy TV");
        appName.setTextColor(0xFFF8FAFC);
        appName.setTextSize(22);
        appName.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams appNameLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        appNameLp.rightMargin = dip(16);
        header.addView(appName, appNameLp);

        countdownView = new TextView(this);
        countdownView.setTextColor(0xFFF8FAFC);
        countdownView.setTextSize(14);
        countdownView.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        countdownView.setSingleLine(true);
        countdownView.setEllipsize(android.text.TextUtils.TruncateAt.MARQUEE);
        countdownView.setMarqueeRepeatLimit(-1);
        countdownView.setHorizontallyScrolling(true);
        countdownView.setSelected(true);
        countdownView.setPadding(dip(14), dip(9), dip(14), dip(9));
        countdownView.setBackgroundDrawable(createCountdownCardBackground());
        countdownView.setText(formatCountdown(Calendar.getInstance()));
        LinearLayout.LayoutParams countdownLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        countdownLp.setMargins(dip(12), 0, dip(12), 0);
        countdownView.setLayoutParams(countdownLp);
        header.addView(countdownView);

        clockView = new TextView(this);
        clockView.setTextColor(0xFFF8FAFC);
        clockView.setTextSize(15);
        clockView.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        clockView.setSingleLine(true);
        clockView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        clockView.setPadding(dip(16), 0, 0, 0);
        clockView.setText(formatClock(Calendar.getInstance()));
        header.addView(clockView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        rootV.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // --- Tab bar (display-only; D-pad switches groups from the channel list) ---
        HorizontalScrollView hs = new HorizontalScrollView(this);
        categoryScroll = hs;
        hs.setHorizontalScrollBarEnabled(false);
        tabsRow = new LinearLayout(this);
        tabsRow.setOrientation(LinearLayout.HORIZONTAL);
        tabsRow.setPadding(dip(14), dip(8), dip(14), dip(8));
        hs.addView(tabsRow);
        rootV.addView(hs, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        buildTabs();

        // --- Channel list ---
        final ListView list = new ListView(this);
        channelList = list;
        list.setFocusable(true);
        list.setOnKeyListener(new View.OnKeyListener() {
            @Override public boolean onKey(View view, int keyCode, KeyEvent event) {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (keyCode != KeyEvent.KEYCODE_DPAD_LEFT && keyCode != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
                moveCategory(keyCode == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1);
                return true;
            }
        });
        list.setPadding(dip(22), dip(12), dip(22), dip(16));
        list.setClipToPadding(false);
        list.setBackgroundColor(0xFF0F0B14);
        list.setCacheColorHint(0xFF0F0B14);
        list.setDivider(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        list.setDividerHeight(dip(7));
        list.setSelector(android.R.color.transparent);
        adapter = new ArrayAdapter<Channel>(this, android.R.layout.simple_list_item_1, shown) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TextView tv = (TextView) super.getView(position, convertView, parent);
                boolean focused = list != null && list.getSelectedItemPosition() == position && list.hasFocus();
                tv.setTextColor(0xFFF8FAFC);
                tv.setTextSize(20);
                tv.setTypeface(null, focused ? Typeface.BOLD : Typeface.NORMAL);
                tv.setGravity(Gravity.CENTER_VERTICAL);
                tv.setPadding(dip(24), dip(15), dip(20), dip(15));
                tv.setFocusable(false);
                tv.setBackgroundDrawable(createChannelCardBackground(focused));
                CharSequence channelName = shown.get(position).name;
                tv.setText(focused ? "●  " + channelName : channelName);
                if (focused) {
                    android.text.SpannableString styled = new android.text.SpannableString("●  " + channelName);
                    styled.setSpan(new android.text.style.ForegroundColorSpan(0xFFF472B6), 0, 1,
                            android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    tv.setText(styled);
                }
                return tv;
            }
        };
        list.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (adapter != null) adapter.notifyDataSetChanged();
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });
        list.setAdapter(adapter);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int pos, long id) {
                Channel c = shown.get(pos);
                ChannelSession.open(shown, pos);
                Intent i = new Intent(MainActivity.this, PlayerActivity.class);
                i.putExtra(PlayerActivity.EXTRA_URL, c.url);
                i.putExtra(PlayerActivity.EXTRA_NAME, c.name);
                startActivityForResult(i, REQUEST_PLAYER);
            }
        });
        rootV.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(rootV);
        refilter();
        // Focus thẳng vào item đầu của danh sách; thanh nhóm không nhận focus mặc định.
        if (list.getSelectedItemPosition() < 0) list.setSelection(0);
        list.requestFocus();
        uiHandler.post(clockTick);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_PLAYER || channelList == null) return;

        int index = resultCode == RESULT_OK && data != null
                ? data.getIntExtra(EXTRA_RETURN_INDEX, ChannelSession.index) : ChannelSession.index;
        if (index >= 0 && index < ChannelSession.channels.size()) {
            String lastUrl = ChannelSession.channels.get(index).url;
            for (int i = 0; i < shown.size(); i++) {
                if (lastUrl.equals(shown.get(i).url)) {
                    index = i;
                    break;
                }
            }
        }
        if (index >= 0 && index < shown.size()) {
            channelList.setSelection(index);
            final int focusIndex = index;
            channelList.post(new Runnable() {
                @Override public void run() {
                    if (channelList != null && focusIndex < shown.size()) {
                        channelList.setSelection(focusIndex);
                        channelList.requestFocus();
                    }
                }
            });
        }
        ChannelSession.reset();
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

        List<String> todayEvents = buildUpcomingEvents(date, lunar, 0);
        if (!todayEvents.isEmpty()) {
            StringBuilder todayText = new StringBuilder("Hôm nay: ");
            int eventCount = Math.min(3, todayEvents.size());
            for (int i = 0; i < eventCount; i++) {
                if (todayText.length() > 7) todayText.append("  •  ");
                todayText.append(todayEvents.get(i));
            }
            return todayText.toString();
        }

        List<String> upcoming = buildUpcomingEvents(date, lunar, 3);
        if (upcoming.isEmpty()) return "";
        StringBuilder text = new StringBuilder();
        for (String item : upcoming) {
            if (text.length() > 0) text.append("  •  ");
            text.append(item);
        }
        return text.toString();
    }

    /** Build the next events in date order, keeping at most one ordinary lunar marker. */
    private List<String> buildUpcomingEvents(Calendar date, int[] lunar, int limit) {
        List<int[]> found = new ArrayList<>();  // {offset, typeIndex}
        // 0 Mồng 1, 1 Rằm, 2 Tết Dương, 3 Giỗ Tổ, 4 30/4, 5 1/5,
        // 6 Quốc khánh, 7 Ông Công Ông Táo, 8 Tết Nguyên đán, 9 Tết Trung thu.
        String[] names = {
                "Mồng 1", "Rằm", "Tết Dương", "Giỗ Tổ Hùng Vương",
                "30/4", "1/5", "2/9", "Ông Công Ông Táo",
                "Tết Nguyên đán", "Tết Trung thu"
        };

        for (int offset = 0; offset <= (limit == 0 ? 0 : 400); offset++) {
            Calendar candidate = (Calendar) date.clone();
            candidate.add(Calendar.DAY_OF_YEAR, offset);
            int d = candidate.get(Calendar.DAY_OF_MONTH);
            int m = candidate.get(Calendar.MONTH) + 1;
            int[] next = LunarDate.convertSolar2Lunar(d, m,
                    candidate.get(Calendar.YEAR), 7);

            // These lunar dates are represented by their major holiday name only.
            if (next[0] == 1 && next[1] == 1) {
                addEvent(found, offset, 8);
            } else if (next[0] == 1) {
                addEvent(found, offset, 0);
            }
            if (next[0] == 15 && next[1] == 8 && next[3] == 0) {
                addEvent(found, offset, 9);
            } else if (next[0] == 15) {
                addEvent(found, offset, 1);
            }

            if (d == 1 && m == 1) addEvent(found, offset, 2);
            if (next[0] == 10 && next[1] == 3 && next[3] == 0) addEvent(found, offset, 3);
            if (d == 30 && m == 4) addEvent(found, offset, 4);
            if (d == 1 && m == 5) addEvent(found, offset, 5);
            if (d == 2 && m == 9) addEvent(found, offset, 6);
            if (next[0] == 23 && next[1] == 12 && next[3] == 0) addEvent(found, offset, 7);
        }

        Collections.sort(found, new java.util.Comparator<int[]>() {
            @Override public int compare(int[] a, int[] b) {
                if (a[0] != b[0]) return Integer.compare(a[0], b[0]);
                return Integer.compare(a[1], b[1]);
            }
        });

        List<String> labels = new ArrayList<>();
        boolean hasLunarMarker = false;
        for (int[] event : found) {
            boolean lunarMarker = event[1] == 0 || event[1] == 1;
            if (lunarMarker && hasLunarMarker) continue;
            if (limit > 0 && labels.size() >= limit) break;

            String eventName = names[event[1]];
            if (lunarMarker) {
                Calendar lunarDate = (Calendar) date.clone();
                lunarDate.add(Calendar.DAY_OF_YEAR, event[0]);
                int[] lunarEvent = LunarDate.convertSolar2Lunar(
                        lunarDate.get(Calendar.DAY_OF_MONTH),
                        lunarDate.get(Calendar.MONTH) + 1,
                        lunarDate.get(Calendar.YEAR), 7);
                eventName += " tháng " + lunarMonthName(lunarEvent[1]);
                hasLunarMarker = true;
            }
            if (event[0] == 0) {
                labels.add(eventName);
            } else {
                labels.add(eventName + ": " + event[0] + " ngày");
            }
        }
        return labels;
    }

    private String lunarMonthName(int month) {
        if (month == 1) return "Giêng";
        if (month == 12) return "Chạp";
        return String.valueOf(month);
    }

    private void addEvent(List<int[]> found, int offset, int typeIndex) {
        for (int[] item : found) {
            if (item[0] == offset && item[1] == typeIndex) return;
        }
        found.add(new int[]{offset, typeIndex});
    }

    private android.graphics.drawable.Drawable createCountdownCardBackground() {
        android.graphics.drawable.GradientDrawable shape = new android.graphics.drawable.GradientDrawable();
        shape.setColor(0xFF231C2C);
        shape.setCornerRadius(dip(18));
        shape.setStroke(dip(1), 0x663F3449);
        return shape;
    }

    private android.graphics.drawable.Drawable createMainBackground() {
        android.graphics.drawable.GradientDrawable gradient = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF0F0B14, 0xFF17121E});
        gradient.setGradientType(android.graphics.drawable.GradientDrawable.LINEAR_GRADIENT);
        return gradient;
    }

    private android.graphics.drawable.Drawable createChannelCardBackground(boolean focused) {
        android.graphics.drawable.GradientDrawable shape = new android.graphics.drawable.GradientDrawable();
        shape.setColor(focused ? 0xFF8A2454 : 0xFF1E1726);
        shape.setCornerRadius(dip(11));
        shape.setStroke(dip(focused ? 2 : 1), focused ? 0xFFF472B6 : 0x33231C2C);
        return shape;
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
            "Nguồn playlist: " + playlistUpdater.getModeLabel(),
            (getSharedPreferences("app_settings", MODE_PRIVATE)
                    .getBoolean("auto_start_on_boot", false)
                    ? "Tắt tự khởi động khi bật TV" : "Bật tự khởi động khi bật TV"),
            "Mở Cài đặt hệ thống",
            "Ứng dụng trên TV",
            "Đặt làm Launcher mặc định",
            "Thông tin cập nhật"
        };

        android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this)
                .setTitle("Cài đặt MyLy TV")
                .setItems(options, new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface ignored, int which) {
                        switch (which) {
                            case 0:
                                playlistUpdater.startUpdate(true);
                                Toast.makeText(MainActivity.this, "Đang cập nhật…", Toast.LENGTH_SHORT).show();
                                break;
                            case 1:
                                showPlaylistModeDialog();
                                break;
                            case 2:
                                android.content.SharedPreferences prefs = getSharedPreferences("app_settings", MODE_PRIVATE);
                                boolean enabled = !prefs.getBoolean("auto_start_on_boot", false);
                                prefs.edit().putBoolean("auto_start_on_boot", enabled).apply();
                                Toast.makeText(MainActivity.this,
                                        enabled ? "Đã bật tự khởi động khi bật TV" : "Đã tắt tự khởi động khi bật TV",
                                        Toast.LENGTH_SHORT).show();
                                break;
                            case 3:
                                startActivity(new Intent(android.provider.Settings.ACTION_SETTINGS));
                                break;
                            case 4:
                                openInstalledAppsSettings();
                                break;
                            case 5:
                                openHomeLauncherChooser();
                                break;
                            case 6:
                                Toast.makeText(MainActivity.this, playlistUpdater.getLastUpdateInfo(), Toast.LENGTH_LONG).show();
                                break;
                        }
                    }
                }).create();
        dialog.show();
        styleDialog(dialog);
    }

    private void openInstalledAppsSettings() {
        try {
            Intent homeIntent = new Intent(Intent.ACTION_MAIN);
            homeIntent.addCategory(Intent.CATEGORY_HOME);
            java.util.List<android.content.pm.ResolveInfo> homes =
                    getPackageManager().queryIntentActivities(homeIntent, 0);
            for (android.content.pm.ResolveInfo info : homes) {
                if (info == null || info.activityInfo == null) continue;
                String packageName = info.activityInfo.packageName;
                if (packageName == null || packageName.equals(getPackageName())) continue;
                android.content.pm.ApplicationInfo appInfo = info.activityInfo.applicationInfo;
                if (appInfo == null
                        || (appInfo.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) == 0) continue;
                Intent launchHome = new Intent(Intent.ACTION_MAIN);
                launchHome.addCategory(Intent.CATEGORY_HOME);
                launchHome.setComponent(new android.content.ComponentName(
                        packageName, info.activityInfo.name));
                launchHome.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try {
                    startActivity(launchHome);
                    return;
                } catch (Exception ignored) {
                    // Continue to another non-MyLy home activity.
                }
            }
        } catch (Exception ignored) {
            // Use the system app-management screens below if launcher discovery fails.
        }

        Intent[] intents = {
                new Intent(android.provider.Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS),
                new Intent(android.provider.Settings.ACTION_APPLICATION_SETTINGS),
                new Intent(android.provider.Settings.ACTION_SETTINGS)
        };
        for (Intent intent : intents) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                startActivity(intent);
                return;
            } catch (Exception ignored) {
                // Try the next system settings screen available on this TV.
            }
        }
        Toast.makeText(this, "Không thể mở danh sách ứng dụng trên TV", Toast.LENGTH_LONG).show();
    }

    private void openHomeLauncherChooser() {
        Intent home = new Intent(Intent.ACTION_MAIN);
        home.addCategory(Intent.CATEGORY_HOME);
        home.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(home);
        } catch (Exception firstError) {
            try {
                if (android.os.Build.VERSION.SDK_INT >= 21) {
                    startActivity(new Intent("android.settings.HOME_SETTINGS"));
                } else {
                    startActivity(new Intent(android.provider.Settings.ACTION_SETTINGS));
                }
            } catch (Exception secondError) {
                Toast.makeText(this, "Tidak dapat membuka pengaturan launcher", Toast.LENGTH_LONG).show();
            }
        }
    }

    private void styleDialog(android.app.AlertDialog dialog) {
        if (dialog == null || dialog.getWindow() == null) return;
        dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0xFF17121E));
        int titleId = getResources().getIdentifier("alertTitle", "id", "android");
        TextView title = titleId != 0 ? (TextView) dialog.findViewById(titleId) : null;
        if (titleId != 0 && title != null) {
            title.setTextColor(0xFFF8FAFC);
            title.setTextSize(21);
        }
        android.widget.ListView choices = dialog.getListView();
        if (choices != null) {
            choices.setBackgroundColor(0xFF17121E);
            choices.setDivider(new android.graphics.drawable.ColorDrawable(0xFF33263A));
            choices.setDividerHeight(dip(1));
            choices.setSelector(createDialogSelector());
            choices.setFocusable(true);
            choices.setItemsCanFocus(false);
            for (int i = 0; i < choices.getChildCount(); i++) {
                View child = choices.getChildAt(i);
                if (child instanceof TextView) {
                    ((TextView) child).setTextColor(0xFFF8FAFC);
                    child.setPadding(dip(22), dip(15), dip(22), dip(15));
                }
            }
        }
    }

    private android.graphics.drawable.Drawable createDialogSelector() {
        android.graphics.drawable.StateListDrawable selector = new android.graphics.drawable.StateListDrawable();
        selector.addState(new int[]{android.R.attr.state_focused}, channelCardDrawable(0xFF8A2454, 0xFFF472B6, 2));
        selector.addState(new int[]{android.R.attr.state_pressed}, channelCardDrawable(0xFF8A2454, 0xFFF472B6, 2));
        selector.addState(StateSet.WILD_CARD, new ColorDrawable(Color.TRANSPARENT));
        return selector;
    }

    private android.graphics.drawable.Drawable channelCardDrawable(int fill, int stroke, int widthDp) {
        android.graphics.drawable.GradientDrawable shape = new android.graphics.drawable.GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dip(10));
        shape.setStroke(dip(widthDp), stroke);
        return shape;
    }

    private void showPlaylistModeDialog() {
        final String[] labels = {"Tự động (Android 4.4.4)", "Chỉ HTTP", "All (TV đời mới)"};
        android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this)
                .setTitle("Nguồn playlist")
                .setSingleChoiceItems(labels, "http-only".equals(playlistUpdater.getCurrentMode()) ? 1
                        : "all".equals(playlistUpdater.getCurrentMode()) ? 2 : 0,
                        new android.content.DialogInterface.OnClickListener() {
                            @Override public void onClick(android.content.DialogInterface dialog, int which) {
                                String mode = which == 1 ? "http-only" : which == 2 ? "all" : "android44";
                                playlistUpdater.setMode(mode);
                                dialog.dismiss();
                                Toast.makeText(MainActivity.this, "Đang tải: " + playlistUpdater.getModeLabel(),
                                        Toast.LENGTH_SHORT).show();
                            }
                        }).setNegativeButton("Đóng", null).create();
        dialog.show();
        styleDialog(dialog);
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
        // Tab views are indicators only; D-pad navigation remains in the channel list.
        for (final String cat : categories) {
            final TextView tab = new TextView(this);
            tab.setText(cat);
            tab.setTextSize(17);
            tab.setPadding(dip(15), dip(7), dip(15), dip(7));
            tab.setFocusable(false);
            tab.setFocusableInTouchMode(false);
            tab.setBackgroundDrawable(tabBackground());
            tab.setSelected(cat.equals(current));
            tab.setTextColor(cat.equals(current) ? 0xFFF8FAFC : 0xFFCBD5E1);
            tab.setTypeface(null, cat.equals(current) ? Typeface.BOLD : Typeface.NORMAL);
            LinearLayout.LayoutParams tabLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tabLp.setMargins(0, 0, dip(11), 0);
            tabsRow.addView(tab, tabLp);
        }
    }

    private void moveCategory(int delta) {
        if (categories.isEmpty() || channelList == null) return;
        int index = categories.indexOf(current);
        if (index < 0) index = 0;
        int next = (index + delta + categories.size()) % categories.size();
        if (next == index) return;
        selectCategory(categories.get(next));
        if (categoryScroll != null && next < tabsRow.getChildCount()) {
            final View activeTab = tabsRow.getChildAt(next);
            categoryScroll.post(new Runnable() {
                @Override public void run() {
                    int scrollX = Math.max(0, activeTab.getLeft() - (categoryScroll.getWidth() - activeTab.getWidth()) / 2);
                    categoryScroll.smoothScrollTo(scrollX, 0);
                }
            });
        }
        channelList.setSelection(0);
        channelList.requestFocus();
    }

    private void selectCategory(String cat) {
        if (current.equals(cat)) {
            for (int i = 0; i < tabsRow.getChildCount(); i++) {
                TextView t = (TextView) tabsRow.getChildAt(i);
                boolean sel = t.getText().toString().equals(current);
                t.setSelected(sel);
                t.setTextColor(sel ? 0xFFF8FAFC : 0xFFCBD5E1);
                t.setTypeface(null, sel ? Typeface.BOLD : Typeface.NORMAL);
            }
        } else {
            current = cat;
            for (int i = 0; i < tabsRow.getChildCount(); i++) {
                TextView t = (TextView) tabsRow.getChildAt(i);
                boolean sel = t.getText().toString().equals(current);
                t.setSelected(sel);
                t.setTextColor(sel ? 0xFFF8FAFC : 0xFFCBD5E1);
                t.setTypeface(null, sel ? Typeface.BOLD : Typeface.NORMAL);
            }
            refilter();
        }
    }

    /** selected = solid rose; tabs remain display-only and never take D-pad focus. */
    private StateListDrawable tabBackground() {
        StateListDrawable d = new StateListDrawable();
        d.addState(new int[]{android.R.attr.state_selected}, pillDrawable(0xFFEC4899, 0xFFEC4899));
        d.addState(StateSet.WILD_CARD, pillDrawable(0xFF231C2C, 0xFF35283B));
        return d;
    }

    private android.graphics.drawable.Drawable pillDrawable(int fill, int stroke) {
        android.graphics.drawable.GradientDrawable shape = new android.graphics.drawable.GradientDrawable();
        shape.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
        shape.setColor(fill);
        shape.setCornerRadius(dip(20));
        shape.setStroke(dip(1), stroke);
        return shape;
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
