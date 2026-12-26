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
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.cert.CertPathValidatorException;
import java.security.cert.CertificateExpiredException;
import java.security.cert.CertificateNotYetValidException;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.ArrayList;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLPeerUnverifiedException;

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
    private static final String PREF_MODE = "mode";  // "android44", "http-only" hoặc "all"
    private static final String PREF_LAST_FAIL_MS = "last_fail_ms";
    private static final String PREF_LAST_ERROR = "last_error";  // Thông báo lỗi gần nhất
    private static final String PREF_LAST_ERROR_TIME = "last_error_time";  // Timestamp lỗi

    // URL nguồn playlist
    private static final String URL_ANDROID44 = "https://raw.githubusercontent.com/nguyennhungpotatoes/myly-iptv/main/android44.m3u";
    private static final String URL_HTTP_ONLY = "https://raw.githubusercontent.com/nguyennhungpotatoes/myly-iptv/main/http-only.m3u";
    private static final String URL_ALL = "https://raw.githubusercontent.com/nguyennhungpotatoes/myly-iptv/main/all.m3u";
    // CDN dự phòng (jsdelivr)
    private static final String CDN_ANDROID44 = "https://cdn.jsdelivr.net/gh/nguyennhungpotatoes/myly-iptv@main/android44.m3u";
    private static final String CDN_HTTP_ONLY = "https://cdn.jsdelivr.net/gh/nguyennhungpotatoes/myly-iptv@main/http-only.m3u";
    private static final String CDN_ALL = "https://cdn.jsdelivr.net/gh/nguyennhungpotatoes/myly-iptv@main/all.m3u";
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
        final String selectedMode = getCurrentMode();
        startUpdate(forceUpdate, selectedMode);
    }

    private void startUpdate(final boolean forceUpdate, final String selectedMode) {
        executor.submit(new Runnable() {
            @Override
            public void run() {
                doUpdate(forceUpdate, selectedMode);
            }
        });
    }

    /** Lưu mode đã chọn và tải playlist mới. */
    public void setMode(String mode) {
        String normalized = "http-only".equals(mode) || "all".equals(mode) ? mode : "android44";
        if (!normalized.equals(getCurrentMode())) {
            prefs.edit().putString(PREF_MODE, normalized)
                    .remove(PREF_ETAG).remove(PREF_LAST_MODIFIED).apply();
        }
        startUpdate(true, normalized);
    }

    /** Chuyển đổi tuần tự ba chế độ nguồn. */
    public void switchMode() {
        String current = getCurrentMode();
        String next = "android44".equals(current) ? "http-only"
                : "http-only".equals(current) ? "all" : "android44";
        setMode(next);
    }

    public String getCurrentMode() {
        return prefs.getString(PREF_MODE, "android44");
    }

    public String getModeLabel() {
        String mode = getCurrentMode();
        return "http-only".equals(mode) ? "Chỉ HTTP"
                : "all".equals(mode) ? "All (TV đời mới)" : "Tự động";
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
        String lastError = prefs.getString(PREF_LAST_ERROR, null);
        long lastErrorTime = prefs.getLong(PREF_LAST_ERROR_TIME, 0);

        StringBuilder info = new StringBuilder();

        if (lastUpdate == 0) {
            info.append("Chưa cập nhật từ mạng");
        } else {
            SimpleDateFormat fmt = new SimpleDateFormat("dd/MM/yyyy HH:mm", new Locale("vi", "VN"));
            fmt.setTimeZone(TimeZone.getTimeZone("Asia/Ho_Chi_Minh"));
            info.append(String.format(Locale.US, "%d kênh • %s", count, fmt.format(new Date(lastUpdate))));
        }

        // Hiển thị lỗi gần nhất nếu có
        if (lastError != null && lastErrorTime > 0) {
            SimpleDateFormat fmt = new SimpleDateFormat("HH:mm dd/MM", new Locale("vi", "VN"));
            fmt.setTimeZone(TimeZone.getTimeZone("Asia/Ho_Chi_Minh"));
            info.append("\n\nLỗi gần nhất (").append(fmt.format(new Date(lastErrorTime))).append("):\n");
            info.append(lastError);
        }

        // Hiển thị lỗi TLS nếu có
        if (TlsSetup.lastError != null) {
            info.append("\n\nCảnh báo TLS: ").append(TlsSetup.lastError);
        }
        info.append("\nTLS cipher: ").append(TlsSetup.cipherInfo);

        return info.toString();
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
        final String error;

        DownloadResponse(DownloadResult result, String content) {
            this(result, content, null);
        }

        DownloadResponse(DownloadResult result, String content, String error) {
            this.result = result;
            this.content = content;
            this.error = error;
        }
    }

    private void doUpdate(boolean forceUpdate, String mode) {
        if (!forceUpdate && !shouldUpdate()) {
            Log.d(TAG, "Update not needed yet");
            return;
        }

        if (listener != null) {
            listener.onUpdateStart();
        }

        // Snapshot mode is captured when the job is queued so a later menu selection cannot redirect it.
        String primaryUrl = "http-only".equals(mode) ? URL_HTTP_ONLY
                : "all".equals(mode) ? URL_ALL : URL_ANDROID44;
        String cdnUrl = "http-only".equals(mode) ? CDN_HTTP_ONLY
                : "all".equals(mode) ? CDN_ALL : CDN_ANDROID44;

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

        if (response.result == DownloadResult.FAILED) {
            // Thử CDN jsdelivr, nhưng giữ lại lỗi cụ thể của cả hai nguồn.
            String primaryError = response.error;
            Log.w(TAG, "Primary failed (" + primaryError + "), trying CDN");
            response = downloadPlaylist(cdnUrl, true);
            if (response.result == DownloadResult.FAILED) {
                response = new DownloadResponse(DownloadResult.FAILED, null,
                        "GitHub: " + primaryError + "; CDN: " + response.error);
            }
        }

        if (response.result == DownloadResult.FAILED && HTTP_MIRROR_URL.length() > 0) {
            String priorError = response.error;
            Log.w(TAG, "Primary/CDN failed (" + priorError + "), trying mirror");
            response = downloadPlaylist(HTTP_MIRROR_URL, true);
            if (response.result == DownloadResult.FAILED) {
                response = new DownloadResponse(DownloadResult.FAILED, null,
                        priorError + "; Mirror: " + response.error);
            }
        }

        if (response.result == DownloadResult.UPDATED) {
            if (validateAndSave(response.content, mode)) {
                Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Ho_Chi_Minh"));
                String dayStr = new SimpleDateFormat("yyyyMMdd", Locale.US).format(cal.getTime());
                int count = countChannels("http-only".equals(mode)
                        ? filterHttpOnly(response.content) : response.content);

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
        String failure = response.error != null ? response.error : "Dữ liệu playlist không hợp lệ";
        saveError(failure);
        prefs.edit().putLong(PREF_LAST_FAIL_MS, System.currentTimeMillis()).apply();
        Log.e(TAG, "Playlist update failed: " + failure);
        if (listener != null) {
            listener.onUpdateFail(failure);
        }
    }

    private DownloadResponse downloadPlaylist(String urlStr, boolean skipCache) {
        HttpURLConnection conn = null;
        String requestUrl = urlStr;
        String errorMsg = null;

        try {
            if (skipCache) {
                requestUrl += (requestUrl.indexOf('?') >= 0 ? "&" : "?") + "t=" + System.currentTimeMillis();
            }
            URL url = new URL(requestUrl);
            conn = (HttpURLConnection) url.openConnection();
            // TlsSetup.install() installs TLS 1.2 for API 19 HttpsURLConnection.
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("Cache-Control", "no-cache, no-store, max-age=0");
            conn.setRequestProperty("Pragma", "no-cache");

            if (!skipCache) {
                String etag = prefs.getString(PREF_ETAG, null);
                String lastModified = prefs.getString(PREF_LAST_MODIFIED, null);
                if (etag != null) conn.setRequestProperty("If-None-Match", etag);
                if (lastModified != null) conn.setRequestProperty("If-Modified-Since", lastModified);
            }

            int code = conn.getResponseCode();
            if (code == 304) {
                Log.d(TAG, "304 Not Modified, using cache");
                return new DownloadResponse(DownloadResult.NOT_MODIFIED, null);
            }
            if (code != 200) {
                errorMsg = "HTTP " + code + " từ " + url.getHost();
                Log.w(TAG, errorMsg + " (" + requestUrl + ")");
                saveError(errorMsg);
                return new DownloadResponse(DownloadResult.FAILED, null, errorMsg);
            }

            InputStream in = conn.getInputStream();
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            try {
                while ((line = reader.readLine()) != null) sb.append(line).append("\n");
            } finally {
                reader.close();
            }
            String content = sb.toString();
            if (!validateM3U(content)) {
                errorMsg = prefs.getString(PREF_LAST_ERROR, "M3U không hợp lệ");
                return new DownloadResponse(DownloadResult.FAILED, null, errorMsg);
            }

            if (!skipCache) {
                String etag = conn.getHeaderField("ETag");
                String lastModified = conn.getHeaderField("Last-Modified");
                SharedPreferences.Editor ed = prefs.edit();
                if (etag != null) ed.putString(PREF_ETAG, etag);
                if (lastModified != null) ed.putString(PREF_LAST_MODIFIED, lastModified);
                if (etag != null || lastModified != null) ed.apply();
            }
            return new DownloadResponse(DownloadResult.UPDATED, content);

        } catch (SSLPeerUnverifiedException e) {
            errorMsg = "Không xác minh được TLS peer: " + e.getMessage();
            Log.e(TAG, errorMsg, e);
        } catch (SSLHandshakeException e) {
            Throwable cause = e;
            int depth = 0;
            while (cause != null && depth++ < 10) {
                if (cause instanceof CertificateExpiredException) {
                    errorMsg = "Chứng chỉ đã hết hạn - kiểm tra ngày giờ trên TV";
                    break;
                } else if (cause instanceof CertificateNotYetValidException) {
                    errorMsg = "Chứng chỉ chưa có hiệu lực - kiểm tra ngày giờ trên TV";
                    break;
                } else if (cause instanceof CertPathValidatorException) {
                    errorMsg = "Lỗi xác thực chứng chỉ: " + cause.getMessage();
                    break;
                }
                cause = cause.getCause();
            }
            if (errorMsg == null) errorMsg = "Lỗi bắt tay TLS/SSL: " + e.getMessage();
            Log.e(TAG, errorMsg, e);
        } catch (UnknownHostException e) {
            errorMsg = "Không tìm thấy máy chủ (kiểm tra DNS/mạng)";
            Log.e(TAG, errorMsg, e);
        } catch (SocketTimeoutException e) {
            errorMsg = "Hết thời gian chờ kết nối";
            Log.e(TAG, errorMsg, e);
        } catch (Exception e) {
            errorMsg = "Lỗi mạng: " + e.getClass().getSimpleName()
                    + (e.getMessage() == null ? "" : ": " + e.getMessage());
            Log.e(TAG, "Download error: " + requestUrl, e);
        } finally {
            if (conn != null) conn.disconnect();
        }

        saveError(errorMsg);
        return new DownloadResponse(DownloadResult.FAILED, null, errorMsg);
    }

    private void saveError(String error) {
        prefs.edit()
                .putString(PREF_LAST_ERROR, error)
                .putLong(PREF_LAST_ERROR_TIME, System.currentTimeMillis())
                .apply();
    }

    /**
     * Validate M3U format (không lưu file)
     */
    private boolean validateM3U(String content) {
        if (content == null || content.length() == 0) {
            saveError("Nội dung M3U rỗng");
            return false;
        }

        // Loại BOM nếu có
        String data = content;
        if (data.startsWith("\uFEFF")) {
            data = data.substring(1);
        }

        // Kiểm tra xem có phải HTML error không
        String trimmed = data.trim();
        if (trimmed.startsWith("<") || trimmed.startsWith("<!DOCTYPE")) {
            saveError("Nhận được HTML thay vì M3U");
            return false;
        }

        String[] lines = data.split("\\r?\\n");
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

        if (!foundHeader) {
            saveError("Thiếu header #EXTM3U");
            return false;
        }
        if (!foundChannel) {
            saveError("Không có kênh hợp lệ (0 kênh)");
            return false;
        }

        return true;
    }

    private String filterHttpOnly(String content) {
        StringBuilder filtered = new StringBuilder("#EXTM3U\n");
        String[] lines = content.split("\\r?\\n");
        StringBuilder entry = new StringBuilder();
        boolean hasExtInf = false;
        boolean hasHttpUrl = false;
        for (String raw : lines) {
            String line = raw.trim();
            if (line.length() == 0 || line.startsWith("#EXTM3U")) continue;
            if (line.startsWith("#EXTINF:")) {
                if (hasExtInf && hasHttpUrl) filtered.append(entry);
                entry.setLength(0);
                entry.append(line).append('\n');
                hasExtInf = true;
                hasHttpUrl = false;
            } else if (hasExtInf && line.startsWith("#")) {
                entry.append(line).append('\n');
            } else if (hasExtInf && !line.startsWith("#")) {
                hasHttpUrl = line.startsWith("http://");
                entry.append(line).append('\n');
            }
        }
        if (hasExtInf && hasHttpUrl) filtered.append(entry);
        return filtered.toString();
    }

    /** Validate và lưu playlist, áp dụng bộ lọc mode nếu cần. */
    private boolean validateAndSave(String content, String mode) {
        if (!validateM3U(content)) return false;
        if ("http-only".equals(mode)) {
            content = filterHttpOnly(content);
            if (!validateM3U(content)) return false;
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
                saveError("Lỗi ghi file cache");
                Log.e(TAG, "Failed to rename temp file");
                return false;
            }

            Log.d(TAG, "Playlist saved to cache: " + cacheFile.length() + " bytes");
            return true;
        } catch (Exception e) {
            saveError("Lỗi lưu cache: " + e.getMessage());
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
