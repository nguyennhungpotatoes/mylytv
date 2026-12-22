package com.faizi.tvchannels;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Tự động tải và cập nhật danh sách kênh từ GitHub repo myly-iptv.
 * - Ưu tiên: cache cục bộ → remote URL → assets fallback
 * - TLS 1.2 đã được cài đặt toàn cục qua TlsSetup
 * - Atomic write qua file tạm
 * - Lưu metadata (timestamp, ETag, số kênh) trong SharedPreferences
 * - Lịch kiểm tra: 24h hoặc sau 02:15 sáng (Asia/Ho_Chi_Minh) nếu chưa cập nhật trong ngày
 */
public final class PlaylistUpdater {

    private static final String TAG = "PlaylistUpdater";
    private static final String PREFS_NAME = "playlist_prefs";
    private static final String PREF_LAST_UPDATE_MS = "last_update_ms";
    private static final String PREF_LAST_UPDATE_DAY = "last_update_day";  // yyyyMMdd (Asia/Ho_Chi_Minh)
    private static final String PREF_ETAG = "etag";
    private static final String PREF_LAST_MODIFIED = "last_modified";
    private static final String PREF_CHANNEL_COUNT = "channel_count";
    private static final String PREF_MODE = "mode";  // "android44" hoặc "http-only"
    private static final String PREF_LAST_FAIL_MS = "last_fail_ms";

    // URL nguồn playlist
    private static final String URL_ANDROID44 = "https://raw.githubusercontent.com/nguyennhungpotatoes/myly-iptv/main/android44.m3u";
    private static final String URL_HTTP_ONLY = "https://raw.githubusercontent.com/nguyennhungpotatoes/myly-iptv/main/http-only.m3u";
    // Mirror HTTP thuần (mặc định rỗng, bật sau khi tôi deploy hosting)
    private static final String HTTP_MIRROR_URL = "";  // Ví dụ: "http://cannhatheky.vn/iptv/android44.php"

    // Cache file
    private static final String CACHE_FILENAME = "channels_cache.m3u";
    private static final String CACHE_TEMP_FILENAME = "channels_cache.m3u.tmp";

    // Lịch cập nhật
    private static final long UPDATE_INTERVAL_MS = 24 * 60 * 60 * 1000L;  // 24 giờ
    private static final long MIN_RETRY_INTERVAL_MS = 30 * 60 * 1000L;    // 30 phút
    private static final int UPDATE_HOUR_VN = 2;  // 02:15 sáng
    private static final int UPDATE_MINUTE_VN = 15;

    // Timeout
    private static final int CONNECT_TIMEOUT_MS = 10000;  // 10s
    private static final int READ_TIMEOUT_MS = 15000;     // 15s

    private final Context context;
    private final SharedPreferences prefs;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private volatile UpdateListener listener;

    public interface UpdateListener {
        void onUpdateStart();
        void onUpdateSuccess(int channelCount, String timestamp);
        void onUpdateFail(String error);
    }

    public PlaylistUpdater(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public void setUpdateListener(UpdateListener listener) {
        this.listener = listener;
    }

    /**
     * Kiểm tra xem có cần cập nhật không (không chặn UI thread)
     * - Chưa từng tải thành công
     * - Đã quá 24 giờ
     * - Đã qua 02:15 sáng và ngày mới (Asia/Ho_Chi_Minh)
     */
    public boolean shouldUpdate() {
        long lastUpdate = prefs.getLong(PREF_LAST_UPDATE_MS, 0);
        long lastFail = prefs.getLong(PREF_LAST_FAIL_MS, 0);
        long now = System.currentTimeMillis();

        // Chưa từng tải thành công
        if (lastUpdate == 0) {
            return true;
        }

        // Thất bại gần đây → chờ 30 phút
        if (lastFail > lastUpdate && (now - lastFail) < MIN_RETRY_INTERVAL_MS) {
            return false;
        }

        // Đã quá 24 giờ
        if ((now - lastUpdate) > UPDATE_INTERVAL_MS) {
            return true;
        }

        // Kiểm tra xem đã qua 02:15 sáng (Asia/Ho_Chi_Minh) và ngày mới chưa
        try {
            Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Ho_Chi_Minh"));
            String todayStr = new SimpleDateFormat("yyyyMMdd", Locale.US).format(cal.getTime());
            String lastUpdateDay = prefs.getString(PREF_LAST_UPDATE_DAY, "");

            if (!todayStr.equals(lastUpdateDay)) {
                int hour = cal.get(Calendar.HOUR_OF_DAY);
                int minute = cal.get(Calendar.MINUTE);
                // Sau 02:15 sáng
                if (hour > UPDATE_HOUR_VN || (hour == UPDATE_HOUR_VN && minute >= UPDATE_MINUTE_VN)) {
                    return true;
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Error checking update schedule", e);
        }

        return false;
    }

    /**
     * Bắt đầu cập nhật trong background thread
     */
    public void startUpdate(final boolean forceUpdate) {
        executor.submit(new Runnable() {
            @Override
            public void run() {
                doUpdate(forceUpdate);
            }
        });
    }

    /**
     * Chuyển đổi chế độ nguồn (android44 ↔ http-only) và tải lại
     */
    public void switchMode() {
        String current = prefs.getString(PREF_MODE, "android44");
        String newMode = current.equals("android44") ? "http-only" : "android44";
        // Xóa ETag/Last-Modified cũ khi chuyển chế độ để không gửi nhầm header của chế độ cũ
        prefs.edit()
                .putString(PREF_MODE, newMode)
                .remove(PREF_ETAG)
                .remove(PREF_LAST_MODIFIED)
                .apply();
        startUpdate(true);
    }

    public String getCurrentMode() {
        return prefs.getString(PREF_MODE, "android44");
    }

    /**
     * Lấy file cache (nếu tồn tại), fallback về assets
     */
    public File getCacheOrAssets() {
        File cacheFile = new File(context.getFilesDir(), CACHE_FILENAME);
        if (cacheFile.exists() && cacheFile.length() > 0) {
            return cacheFile;
        }
        return null;  // MainActivity sẽ fallback về assets
    }

    public String getLastUpdateInfo() {
        long lastUpdate = prefs.getLong(PREF_LAST_UPDATE_MS, 0);
        int count = prefs.getInt(PREF_CHANNEL_COUNT, 0);
        if (lastUpdate == 0) {
            return "Chưa cập nhật từ mạng";
        }
        SimpleDateFormat fmt = new SimpleDateFormat("dd/MM/yyyy HH:mm", new Locale("vi", "VN"));
        fmt.setTimeZone(TimeZone.getTimeZone("Asia/Ho_Chi_Minh"));
        return String.format(Locale.US, "%d kênh • %s", count, fmt.format(new Date(lastUpdate)));
    }

    // ---- Private implementation ----

    private enum DownloadResult {
        UPDATED,       // Có nội dung mới
        NOT_MODIFIED,  // HTTP 304 - cache vẫn hợp lệ
        FAILED         // Lỗi mạng/HTTP/validation
    }

    private static class DownloadResponse {
        final DownloadResult result;
        final String content;

        DownloadResponse(DownloadResult result, String content) {
            this.result = result;
            this.content = content;
        }
    }

    private void doUpdate(boolean forceUpdate) {
        if (!forceUpdate && !shouldUpdate()) {
            Log.d(TAG, "Update not needed yet");
            return;
        }

        if (listener != null) {
            listener.onUpdateStart();
        }

        String mode = prefs.getString(PREF_MODE, "android44");
        String primaryUrl = mode.equals("http-only") ? URL_HTTP_ONLY : URL_ANDROID44;

        // Thử URL chính
        DownloadResponse response = downloadPlaylist(primaryUrl, forceUpdate);

        if (response.result == DownloadResult.NOT_MODIFIED) {
            // Cache vẫn hợp lệ, cập nhật timestamp kiểm tra
            Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Ho_Chi_Minh"));
            String dayStr = new SimpleDateFormat("yyyyMMdd", Locale.US).format(cal.getTime());
            prefs.edit()
                    .putLong(PREF_LAST_UPDATE_MS, System.currentTimeMillis())
                    .putString(PREF_LAST_UPDATE_DAY, dayStr)
                    .apply();
            Log.d(TAG, "304 Not Modified, cache still valid");
            if (listener != null) {
                int count = prefs.getInt(PREF_CHANNEL_COUNT, 0);
                listener.onUpdateSuccess(count, dayStr);
            }
            return;
        }

        if (response.result == DownloadResult.FAILED && HTTP_MIRROR_URL.length() > 0) {
            // Thử mirror chỉ khi URL chính lỗi (không phải 304)
            Log.w(TAG, "Primary failed, trying mirror");
            response = downloadPlaylist(HTTP_MIRROR_URL, true);  // Mirror luôn bỏ qua ETag
        }

        if (response.result == DownloadResult.UPDATED) {
            // Validate và lưu
            if (validateAndSave(response.content)) {
                // Cập nhật metadata
                Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Ho_Chi_Minh"));
                String dayStr = new SimpleDateFormat("yyyyMMdd", Locale.US).format(cal.getTime());
                int count = countChannels(response.content);

                prefs.edit()
                        .putLong(PREF_LAST_UPDATE_MS, System.currentTimeMillis())
                        .putString(PREF_LAST_UPDATE_DAY, dayStr)
                        .putInt(PREF_CHANNEL_COUNT, count)
                        .apply();

                Log.i(TAG, "Playlist updated successfully: " + count + " channels");
                if (listener != null) {
                    listener.onUpdateSuccess(count, dayStr);
                }
                return;
            } else {
                Log.e(TAG, "Playlist validation failed");
            }
        }

        // Lỗi → ghi timestamp thất bại (kích hoạt cooldown 30 phút)
        prefs.edit().putLong(PREF_LAST_FAIL_MS, System.currentTimeMillis()).apply();
        if (listener != null) {
            listener.onUpdateFail("Không thể kết nối hoặc dữ liệu không hợp lệ");
        }
    }

    private DownloadResponse downloadPlaylist(String urlStr, boolean skipCache) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            // TlsSetup.install() đã cài SSLSocketFactory toàn cục, không cần cấu hình thêm

            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("Accept-Encoding", "gzip");

            // Gửi ETag/Last-Modified nếu có (trừ khi skipCache = true)
            if (!skipCache) {
                String etag = prefs.getString(PREF_ETAG, null);
                String lastModified = prefs.getString(PREF_LAST_MODIFIED, null);
                if (etag != null) conn.setRequestProperty("If-None-Match", etag);
                if (lastModified != null) conn.setRequestProperty("If-Modified-Since", lastModified);
            }

            int code = conn.getResponseCode();
            if (code == 304) {
                // Not Modified → cache vẫn hợp lệ, không coi là lỗi
                Log.d(TAG, "304 Not Modified, using cache");
                return new DownloadResponse(DownloadResult.NOT_MODIFIED, null);
            }
            if (code != 200) {
                Log.w(TAG, "HTTP " + code + " from " + urlStr);
                return new DownloadResponse(DownloadResult.FAILED, null);
            }

            // Đọc nội dung
            InputStream in = conn.getInputStream();
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line).append('\n');
            }
            reader.close();

            // Lưu ETag/Last-Modified
            String etag = conn.getHeaderField("ETag");
            String lastModified = conn.getHeaderField("Last-Modified");
            if (etag != null || lastModified != null) {
                SharedPreferences.Editor ed = prefs.edit();
                if (etag != null) ed.putString(PREF_ETAG, etag);
                if (lastModified != null) ed.putString(PREF_LAST_MODIFIED, lastModified);
                ed.apply();
            }

            return new DownloadResponse(DownloadResult.UPDATED, sb.toString());
        } catch (Exception e) {
            Log.e(TAG, "Download error: " + urlStr, e);
            return new DownloadResponse(DownloadResult.FAILED, null);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /**
     * Validate playlist:
     * - Không rỗng
     * - Dòng đầu (sau BOM/khoảng trắng) = #EXTM3U
     * - Có ít nhất 1 cặp #EXTINF: + URL http(s)://
     */
    private boolean validateAndSave(String content) {
        if (content == null || content.length() == 0) {
            return false;
        }

        // Loại BOM nếu có
        if (content.startsWith("\uFEFF")) {
            content = content.substring(1);
        }

        String[] lines = content.split("\\r?\\n");
        boolean foundHeader = false;
        boolean foundChannel = false;
        boolean expectingUrl = false;

        for (String line : lines) {
            line = line.trim();
            if (line.length() == 0) continue;

            if (!foundHeader) {
                if (line.startsWith("#EXTM3U")) {
                    foundHeader = true;
                }
                continue;
            }

            if (line.startsWith("#EXTINF:")) {
                expectingUrl = true;
            } else if (!line.startsWith("#")) {
                // URL line
                if (expectingUrl && (line.startsWith("http://") || line.startsWith("https://"))) {
                    foundChannel = true;
                    expectingUrl = false;
                }
            }
        }

        if (!foundHeader || !foundChannel) {
            Log.w(TAG, "Invalid M3U: header=" + foundHeader + " channel=" + foundChannel);
            return false;
        }

        // Atomic write: ghi vào file tạm, flush, rename
        try {
            File tmpFile = new File(context.getFilesDir(), CACHE_TEMP_FILENAME);
            FileOutputStream out = new FileOutputStream(tmpFile);
            out.write(content.getBytes(StandardCharsets.UTF_8));
            out.flush();
            out.close();

            File cacheFile = new File(context.getFilesDir(), CACHE_FILENAME);
            if (cacheFile.exists()) cacheFile.delete();
            if (!tmpFile.renameTo(cacheFile)) {
                Log.e(TAG, "Failed to rename temp file");
                return false;
            }

            Log.d(TAG, "Playlist saved to cache: " + cacheFile.length() + " bytes");
            return true;
        } catch (Exception e) {
            Log.e(TAG, "Save error", e);
            return false;
        }
    }

    private int countChannels(String content) {
        int count = 0;
        for (String line : content.split("\\r?\\n")) {
            if (line.trim().startsWith("#EXTINF:")) {
                count++;
            }
        }
        return count;
    }

    public void shutdown() {
        executor.shutdown();
    }
}
