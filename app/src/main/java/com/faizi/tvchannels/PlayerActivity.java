package com.faizi.tvchannels;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.OptIn;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.hls.DefaultHlsExtractorFactory;
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory;
import androidx.media3.exoplayer.hls.HlsMediaSource;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@OptIn(markerClass = UnstableApi.class)
public class PlayerActivity extends Activity {

    public static final String EXTRA_URL = "url";
    public static final String EXTRA_NAME = "name";
    private static final long CHANNEL_SWITCH_DEBOUNCE_MS = 350L;
    private static final long OSD_HIDE_DELAY_MS = 3500L;

    // Masquerade as a desktop browser so UA-filtered CDNs (e.g. Cartoon Network) serve us.
    private static final String BROWSER_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/144.0.0.0 Safari/537.36";

    private ExoPlayer player;
    private TextView status;
    private ChannelStatus statusStore;
    private String url;
    private String name;
    private SurfaceView surface;
    private LinearLayout channelOsd;
    private TextView channelNumberView;
    private TextView channelNameView;
    private TextView resolutionView;
    private TextView clockView;
    private int videoWidth;
    private int videoHeight;
    private TextView networkMessage;
    private boolean waitingForNetwork;
    private DefaultTrackSelector trackSelector;
    private int decodeFailures;
    private int sessionIndex = -1;
    private final List<String> channelStreams = new ArrayList<String>();
    private int currentStreamIndex;
    private int initialStreamIndex;
    private boolean failoverExhausted;
    private long bufferingStartedAt;
    private static final long BUFFERING_TIMEOUT_MS = 14_000L;
    private final Runnable failoverRunnable = new Runnable() {
        @Override public void run() {
            if (!done && !isFinishing() && isNetworkConnected()) {
                advanceBackupStream();
            } else if (!isNetworkConnected()) {
                showNetworkMessage(true);
            }
        }
    };
    private final Runnable bufferingTimeout = new Runnable() {
        @Override public void run() {
            if (done || player == null || !isNetworkConnected()
                    || player.getPlaybackState() != Player.STATE_BUFFERING) return;
            if (bufferingStartedAt > 0
                    && System.currentTimeMillis() - bufferingStartedAt >= BUFFERING_TIMEOUT_MS) {
                onStreamFailure();
            }
        }
    };
    private final Runnable pendingChannelSwitch = new Runnable() {
        @Override public void run() {
            if (done || sessionIndex < 0 || sessionIndex >= ChannelSession.channels.size()) return;
            Channel target = ChannelSession.channels.get(sessionIndex);
            url = target.url;
            name = target.name;
            ChannelSession.setCurrent(sessionIndex);
            everReady = false;
            retries = 0;
            decodeFailures = 0;
            prepareChannelStreams();
            showChannelOsd();
            if (!isNetworkConnected()) {
                waitingForNetwork = true;
                showNetworkMessage(true);
                if (player != null) {
                    player.stop();
                }
                startNetworkPolling();
                return;
            }
            waitingForNetwork = false;
            showNetworkMessage(false);
            if (player == null) return;
            startCurrentStream();
        }
    };

    private final Handler handler = new Handler();
    private boolean everReady;   // stream actually rendered at least once
    private boolean done;        // we've decided to give up and leave
    private int retries;
    private static final int MAX_RETRIES = 5;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TlsSetup.install(getApplicationContext());

        statusStore = new ChannelStatus(this);
        url = getIntent().getStringExtra(EXTRA_URL);
        name = getIntent().getStringExtra(EXTRA_NAME);
        sessionIndex = ChannelSession.index;
        if (sessionIndex >= 0 && sessionIndex < ChannelSession.channels.size()) {
            Channel target = ChannelSession.channels.get(sessionIndex);
            url = target.url;
            name = target.name;
        } else {
            sessionIndex = -1;
        }
        prepareChannelStreams();

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        SurfaceView surfaceView = new SurfaceView(this);
        surface = surfaceView;
        root.addView(surface, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        status = new TextView(this);
        status.setTextColor(Color.WHITE);
        status.setTextSize(18);
        status.setGravity(Gravity.CENTER);
        status.setText("Đang tải... " + (name != null ? name : "") + "\n"
                + "(Nhấn ▲ Lên để đổi chất lượng: " + Quality.NAMES[Quality.get(this)] + ")");
        root.addView(status, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));
        channelOsd = new LinearLayout(this);
        channelOsd.setOrientation(LinearLayout.HORIZONTAL);
        channelOsd.setGravity(Gravity.CENTER_VERTICAL);
        channelOsd.setPadding(dip(12), dip(7), dip(12), dip(7));
        android.graphics.drawable.GradientDrawable osdBackground = new android.graphics.drawable.GradientDrawable();
        osdBackground.setColor(0xD91B0E1D);
        osdBackground.setCornerRadius(dip(9));
        osdBackground.setStroke(dip(1), 0xFFEC4899);
        channelOsd.setBackgroundDrawable(osdBackground);

        LinearLayout leftGroup = new LinearLayout(this);
        leftGroup.setOrientation(LinearLayout.HORIZONTAL);
        leftGroup.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams leftGroupLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        channelOsd.addView(leftGroup, leftGroupLp);

        channelNumberView = new TextView(this);
        channelNumberView.setTextColor(0xFFFFFFFF);
        channelNumberView.setTextSize(15);
        channelNumberView.setTypeface(null, android.graphics.Typeface.BOLD);
        channelNumberView.setGravity(Gravity.CENTER);
        channelNumberView.setPadding(dip(9), dip(3), dip(9), dip(3));
        android.graphics.drawable.GradientDrawable numberBg = new android.graphics.drawable.GradientDrawable();
        numberBg.setColor(0xFFEC4899);
        numberBg.setCornerRadius(dip(6));
        channelNumberView.setBackgroundDrawable(numberBg);
        leftGroup.addView(channelNumberView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        channelNameView = new TextView(this);
        channelNameView.setTextColor(0xFFFFFFFF);
        channelNameView.setTextSize(17);
        channelNameView.setTypeface(null, android.graphics.Typeface.BOLD);
        channelNameView.setSingleLine(true);
        channelNameView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams channelNameLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        channelNameLp.leftMargin = dip(8);
        leftGroup.addView(channelNameView, channelNameLp);

        LinearLayout rightGroup = new LinearLayout(this);
        rightGroup.setOrientation(LinearLayout.HORIZONTAL);
        rightGroup.setGravity(Gravity.CENTER_VERTICAL);
        channelOsd.addView(rightGroup, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        resolutionView = new TextView(this);
        resolutionView.setTextColor(0xFFF472B6);
        resolutionView.setTextSize(14);
        resolutionView.setTypeface(null, android.graphics.Typeface.BOLD);
        resolutionView.setGravity(Gravity.CENTER);
        resolutionView.setPadding(dip(7), dip(3), dip(7), dip(3));
        android.graphics.drawable.GradientDrawable resolutionBg = new android.graphics.drawable.GradientDrawable();
        resolutionBg.setColor(0x331B0E1D);
        resolutionBg.setCornerRadius(dip(5));
        resolutionBg.setStroke(dip(1), 0xFFF472B6);
        resolutionView.setBackgroundDrawable(resolutionBg);
        resolutionView.setVisibility(View.GONE);
        rightGroup.addView(resolutionView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        clockView = new TextView(this);
        clockView.setTextColor(0xFFF8FAFC);
        clockView.setTextSize(15);
        clockView.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        LinearLayout.LayoutParams clockLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clockLp.leftMargin = dip(8);
        rightGroup.addView(clockView, clockLp);

        channelOsd.setVisibility(View.GONE);
        FrameLayout.LayoutParams osdLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        osdLp.setMargins(dip(24), 0, dip(24), dip(24));
        root.addView(channelOsd, osdLp);

        networkMessage = new TextView(this);
        networkMessage.setText("Chờ đợi kết nối mạng...");
        networkMessage.setTextColor(0xFFF8FAFC);
        networkMessage.setTextSize(26);
        networkMessage.setGravity(Gravity.CENTER);
        networkMessage.setPadding(dip(28), dip(18), dip(28), dip(18));
        android.graphics.drawable.GradientDrawable networkBackground =
                new android.graphics.drawable.GradientDrawable();
        networkBackground.setColor(0xFF17121E);
        networkBackground.setCornerRadius(dip(16));
        networkBackground.setStroke(dip(1), 0xFFF472B6);
        networkMessage.setBackgroundDrawable(networkBackground);
        networkMessage.setVisibility(View.GONE);
        FrameLayout.LayoutParams networkLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER);
        root.addView(networkMessage, networkLp);
        setContentView(root);

        if (!isNetworkConnected()) {
            waitingForNetwork = true;
            showNetworkMessage(true);
            status.setVisibility(View.GONE);
            startNetworkPolling();
        } else {
            createPlayer();
            startCurrentStream();
        }
        showChannelOsd();
    }

    private void prepareChannelStreams() {
        channelStreams.clear();
        if (sessionIndex < 0 || sessionIndex >= ChannelSession.channels.size()) {
            if (url != null && url.length() > 0) channelStreams.add(url);
        } else {
            Channel selected = ChannelSession.channels.get(sessionIndex);
            String selectedKey = normalizeChannelKey(selected.name);
            for (Channel candidate : ChannelSession.channels) {
                if (candidate.url != null && candidate.url.length() > 0
                        && selectedKey.equals(normalizeChannelKey(candidate.name))
                        && !channelStreams.contains(candidate.url)) {
                    channelStreams.add(candidate.url);
                }
            }
            if (channelStreams.isEmpty() && selected.url != null) channelStreams.add(selected.url);
        }
        currentStreamIndex = channelStreams.indexOf(url);
        if (currentStreamIndex < 0) currentStreamIndex = 0;
        initialStreamIndex = currentStreamIndex;
        failoverExhausted = false;
        bufferingStartedAt = 0L;
        handler.removeCallbacks(failoverRunnable);
        handler.removeCallbacks(bufferingTimeout);
    }

    private String normalizeChannelKey(String name) {
        if (name == null) return "";
        String key = name.toLowerCase(Locale.US).trim().replaceAll("\\s+", " ");
        boolean changed;
        do {
            String previous = key;
            key = key.replaceAll("\\s*\\[[^\\]]*\\]\\s*$", "")
                    .replaceAll("\\s*\\([^\\)]*\\)\\s*$", "")
                    .replaceAll("(?i)(?:\\s+|^)(?:hd|fhd|sd|4k|hevc|backup|du phong|server\\s+\\d+|luong\\s+\\d+)\\s*$", "")
                    .trim().replaceAll("\\s+", " ");
            changed = !key.equals(previous);
        } while (changed);
        return key;
    }

    private void startCurrentStream() {
        if (player == null || !isNetworkConnected()) return;
        if (!channelStreams.isEmpty()) {
            currentStreamIndex = Math.max(0, Math.min(currentStreamIndex, channelStreams.size() - 1));
            url = channelStreams.get(currentStreamIndex);
        }
        done = false;
        retries = 0;
        decodeFailures = 0;
        waitingForNetwork = false;
        showNetworkMessage(false);
        status.setVisibility(View.VISIBLE);
        status.setText("Đang tải... " + (name != null ? name : ""));
        player.setMediaSource(createMediaSource(url), true);
        player.prepare();
        player.setPlayWhenReady(true);
    }

    /** Builds (or rebuilds) the player with the current quality and TLS setup. */
    private void createPlayer() {
        trackSelector = new DefaultTrackSelector(this);
        Quality.apply(trackSelector, Quality.get(this));
        // Cap the video size at 720p unless the user's quality choice is stricter:
        // a 32" panel gains nothing above it and the API 19 decoder is fragile.
        DefaultTrackSelector.Parameters params = trackSelector.buildUponParameters().build();
        trackSelector.setParameters(trackSelector.buildUponParameters()
                .setMaxVideoSize(Math.min(params.maxVideoWidth, 1280),
                        Math.min(params.maxVideoHeight, 720)));

        // Bigger buffer runway = fewer, shorter stalls on weak/variable links.
        DefaultLoadControl loadControl = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                        30_000,  // min buffer
                        60_000,  // max buffer
                        3_000,   // buffer before playback starts
                        6_000)   // buffer required after a rebuffer
                .build();

        DefaultRenderersFactory renderersFactory = new DefaultRenderersFactory(this);
        renderersFactory.setEnableDecoderFallback(true);

        player = new ExoPlayer.Builder(this, renderersFactory)
                .setTrackSelector(trackSelector)
                .setLoadControl(loadControl)
                .build();
        player.setVideoSurfaceView(surface);

        // startCurrentStream() owns all media-source preparation and retries.
        player.addListener(new Player.Listener() {
            @Override
            public void onVideoSizeChanged(VideoSize size) {
                videoWidth = size.width;
                videoHeight = size.height;
                updateResolutionBadge();
            }

            @Override
            public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_READY) {
                    everReady = true;
                    retries = 0;
                    waitingForNetwork = false;
                    showNetworkMessage(false);
                    status.setVisibility(View.GONE);
                    if (url != null) statusStore.setOk(url);
                    failoverExhausted = false;
                    bufferingStartedAt = 0L;
                    handler.removeCallbacks(bufferingTimeout);
                    handler.removeCallbacks(failoverRunnable);
                } else if (state == Player.STATE_BUFFERING) {
                    waitingForNetwork = false;
                    showNetworkMessage(false);
                    status.setVisibility(View.VISIBLE);
                    status.setText("Đang tải...");
                    bufferingStartedAt = System.currentTimeMillis();
                    handler.removeCallbacks(bufferingTimeout);
                    handler.postDelayed(bufferingTimeout, BUFFERING_TIMEOUT_MS);
                }
            }

            @Override
            public void onPlayerError(final PlaybackException error) {
                Log.e("MyLyTV", "Playback error: " + error.getErrorCodeName(), error);

                // Live edge drift is normal for live HLS: snap back to the live
                // window instead of surfacing a retry toast or a dead-channel path.
                if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW
                        && player != null) {
                    player.seekToDefaultPosition();
                    player.prepare();
                    player.setPlayWhenReady(true);
                    return;
                }

                if (!isNetworkConnected()) {
                    waitingForNetwork = true;
                    showNetworkMessage(true);
                    startNetworkPolling();
                    return;
                }
                final Throwable cause = error.getCause();
                StringBuilder diagnostic = new StringBuilder("Lỗi phát: ")
                        .append(error.getErrorCodeName());
                if (cause != null) {
                    diagnostic.append(" — ").append(cause.getClass().getSimpleName());
                    String causeMessage = cause.getMessage();
                    if (causeMessage != null && causeMessage.length() > 0) {
                        diagnostic.append(": ").append(causeMessage);
                    }
                }
                Log.e("MyLyTV", diagnostic.toString() + " [" + TlsSetup.cipherInfo + "]");
                onStreamFailure();
            }
        });
    }

    private HlsMediaSource createMediaSource(String mediaUrl) {
        Map<String, String> channelHeaders = mediaUrl != null
                ? M3uParser.getRequestHeaders(mediaUrl) : new HashMap<String, String>();
        String channelUserAgent = channelHeaders.remove("User-Agent");
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setUserAgent(channelUserAgent != null ? channelUserAgent : BROWSER_UA)
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(8000)
                .setReadTimeoutMs(10000);
        if (!channelHeaders.isEmpty()) http.setDefaultRequestProperties(channelHeaders);

        return new HlsMediaSource.Factory(http)
                .setExtractorFactory(new DefaultHlsExtractorFactory(
                        DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES
                                | DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS,
                        false))
                .setLoadErrorHandlingPolicy(new DefaultLoadErrorHandlingPolicy(6))
                .createMediaSource(MediaItem.fromUri(mediaUrl));
    }

    private boolean isNetworkConnected() {
        android.net.ConnectivityManager connectivity = (android.net.ConnectivityManager)
                getSystemService(android.content.Context.CONNECTIVITY_SERVICE);
        if (connectivity == null) return false;
        android.net.NetworkInfo active = connectivity.getActiveNetworkInfo();
        return active != null && active.isConnected();
    }

    private void showNetworkMessage(boolean show) {
        if (networkMessage != null) {
            networkMessage.setVisibility(show ? View.VISIBLE : View.GONE);
        }
    }

    private void startNetworkPolling() {
        handler.removeCallbacks(networkPoll);
        handler.post(networkPoll);
    }

    private final Runnable networkPoll = new Runnable() {
        @Override public void run() {
            if (isFinishing()) return;
            if (isNetworkConnected()) {
                waitingForNetwork = false;
                showNetworkMessage(false);
                if (player == null) {
                    createPlayer();
                } else {
                    startCurrentStream();
                }
            } else {
                waitingForNetwork = true;
                showNetworkMessage(true);
                if (player != null) player.stop();
                handler.postDelayed(this, 1800L);
            }
        }
    };

    private void requestChannelSwitch(int direction) {
        if (ChannelSession.channels.isEmpty()) return;
        int count = ChannelSession.channels.size();
        sessionIndex = sessionIndex < 0 ? 0 : (sessionIndex + direction + count) % count;
        handler.removeCallbacks(pendingChannelSwitch);
        handler.postDelayed(pendingChannelSwitch, CHANNEL_SWITCH_DEBOUNCE_MS);
        showChannelOsd();
    }

    private void updateResolutionBadge() {
        if (resolutionView == null) return;
        if (videoWidth <= 0 || videoHeight <= 0) {
            resolutionView.setVisibility(View.GONE);
            return;
        }
        String currentName = name == null ? "" : name.toLowerCase(Locale.US);
        if (currentName.contains("radio") || currentName.contains("fm ")
                || currentName.startsWith("fm") || currentName.contains("audio")) {
            resolutionView.setVisibility(View.GONE);
            return;
        }
        resolutionView.setText(videoHeight + "p");
        resolutionView.setVisibility(View.VISIBLE);
    }

    private void showChannelOsd() {
        if (channelOsd == null) return;
        if (sessionIndex >= 0 && sessionIndex < ChannelSession.channels.size()) {
            Channel channel = ChannelSession.channels.get(sessionIndex);
            channelNumberView.setText(String.valueOf(sessionIndex + 1));
            channelNameView.setText(channel.name != null ? channel.name : "");
        } else {
            channelNumberView.setText("");
            channelNameView.setText(name != null ? name : "");
        }
        clockView.setText(new SimpleDateFormat("HH:mm", Locale.getDefault())
                .format(Calendar.getInstance().getTime()));
        updateResolutionBadge();
        channelOsd.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideOsd);
        handler.postDelayed(hideOsd, OSD_HIDE_DELAY_MS);
    }

    private final Runnable hideOsd = new Runnable() {
        @Override public void run() {
            if (channelOsd != null) channelOsd.setVisibility(View.GONE);
        }
    };

    private int dip(int dp) {
        return (int) (getResources().getDisplayMetrics().density * dp + 0.5f);
    }

    private void releasePlayer() {
        if (player != null) {
            player.release();
            player = null;
        }
    }

    /**
     * A playback error here does NOT mean the channel is dead. On a weak/variable
     * link the buffer drains and ExoPlayer raises a transient load error — that is a
     * bandwidth problem, not a broken stream. So we:
     *   - retry (re-prepare) several times with a short backoff,
     *   - only mark a channel BAD (auto-hide) when it's DEFINITIVELY unplayable
     *     (bad HTTP status / not found / unsupported) AND it never started,
     *   - never hide a channel that already played, or one that only timed out.
     */
    private void onStreamFailure() {
        handler.removeCallbacks(bufferingTimeout);
        bufferingStartedAt = 0L;
        if (!isNetworkConnected()) {
            waitingForNetwork = true;
            showNetworkMessage(true);
            status.setVisibility(View.GONE);
            startNetworkPolling();
            return;
        }
        if (channelStreams.size() < 2 || failoverExhausted) {
            showFailoverExhaustedMessage();
            return;
        }

        int nextIndex = (currentStreamIndex + 1) % channelStreams.size();
        if (nextIndex == initialStreamIndex) {
            failoverExhausted = true;
            showFailoverExhaustedMessage();
            return;
        }
        currentStreamIndex = nextIndex;
        url = channelStreams.get(currentStreamIndex);
        status.setVisibility(View.VISIBLE);
        status.setText("Đang thử nguồn dự phòng...");
        handler.removeCallbacks(failoverRunnable);
        handler.postDelayed(failoverRunnable, 1200L);
    }

    private void advanceBackupStream() {
        if (!isNetworkConnected()) {
            waitingForNetwork = true;
            showNetworkMessage(true);
            status.setVisibility(View.GONE);
            startNetworkPolling();
            return;
        }
        startCurrentStream();
    }

    private void showFailoverExhaustedMessage() {
        handler.removeCallbacks(failoverRunnable);
        status.setVisibility(View.VISIBLE);
        status.setText("Kênh tạm thời không thể xem và sẽ sớm được khắc phục tự động.\n"
                + "Bấm Lên/Xuống để đổi kênh hoặc OK để mở danh sách.");
    }

    private void handlePlayerError(PlaybackException error) {
        if (done || player == null) return;
        int code = error.errorCode;
        Log.e("NDV", "player error " + error.getErrorCodeName() + " (" + code + ")", error);

        // MediaCodec on API 19 can wedge into a broken state after a decode error.
        // First failure: soft-reset. Second: rebuild the whole player once. After
        // that, fall through to the normal dead-channel handling.
        if (code == PlaybackException.ERROR_CODE_DECODING_FAILED) {
            decodeFailures++;
            if (decodeFailures == 1) {
                player.stop();
                player.clearMediaItems();
                status.setVisibility(View.VISIBLE);
                status.setText("Đang khởi động lại bộ giải mã…");
                handler.postDelayed(new Runnable() {
                    @Override public void run() {
                        if (done || player == null) return;
                        player.prepare();
                        player.setPlayWhenReady(true);
                    }
                }, 1500);
                return;
            }
            if (decodeFailures == 2) {
                status.setVisibility(View.VISIBLE);
                status.setText("Đang tạo lại trình phát…");
                handler.postDelayed(new Runnable() {
                    @Override public void run() {
                        if (done) return;
                        releasePlayer();
                        createPlayer();
                    }
                }, 500);
                return;
            }
        }

        boolean definitive =
                code == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
             || code == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND
             || code == PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE
             || code == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED
             || code == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED
             || code == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
             || code == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
             || code == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
             || code == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED;

        // Genuinely unplayable and never got going -> hide it from the list.
        if (definitive && !everReady) {
            giveUp("Can't play this channel\n(" + error.getErrorCodeName() + ").\nIt will be hidden.", true);
            return;
        }

        // Otherwise it's transient / bandwidth -> try to recover.
        if (retries < MAX_RETRIES) {
            retries++;
            status.setVisibility(View.VISIBLE);
            status.setText("Đang tải... (thử lại " + retries + "/" + MAX_RETRIES + ")");
            handler.postDelayed(new Runnable() {
                @Override public void run() {
                    if (done || player == null) return;
                    player.seekToDefaultPosition();   // jump to live edge
                    player.prepare();
                    player.setPlayWhenReady(true);
                }
            }, 1500);
            return;
        }

        // Out of retries. If it played before, it's a weak link — keep it in the list.
        if (everReady) {
            giveUp("Weak connection — playback stopped.\nTry again, pick Low quality, or use Ethernet.", false);
        } else {
            giveUp("Can't reach this channel\n(" + error.getErrorCodeName() + ").", false);
        }
    }

    private void giveUp(String msg, boolean hide) {
        done = true;
        if (hide && url != null) statusStore.setBad(url);
        status.setVisibility(View.VISIBLE);
        status.setText(msg);
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
        handler.postDelayed(new Runnable() {
            @Override public void run() { finish(); }
        }, 3000);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event != null && event.getAction() == KeyEvent.ACTION_DOWN) {
            int keyCode = event.getKeyCode();
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP
                    || keyCode == KeyEvent.KEYCODE_CHANNEL_UP
                    || keyCode == KeyEvent.KEYCODE_PAGE_UP) {
                requestChannelSwitch(1);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                    || keyCode == KeyEvent.KEYCODE_CHANNEL_DOWN
                    || keyCode == KeyEvent.KEYCODE_PAGE_DOWN) {
                requestChannelSwitch(-1);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                returnLastChannelIndex();
                finish();
                return true;
            }
        }
        // Leave Back, Home, Power, Volume, Mute and all other system keys untouched.
        return super.dispatchKeyEvent(event);
    }

    @Override
    public void onBackPressed() {
        returnLastChannelIndex();
        super.onBackPressed();
    }

    private void returnLastChannelIndex() {
        ChannelSession.setCurrent(sessionIndex);
        Intent result = new Intent();
        result.putExtra(MainActivity.EXTRA_RETURN_INDEX, sessionIndex);
        setResult(RESULT_OK, result);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_MENU
                || keyCode == KeyEvent.KEYCODE_INFO) {
            int q = Quality.cycle(this);
            if (trackSelector != null) Quality.apply(trackSelector, q);
            Toast.makeText(this, "Quality: " + Quality.NAMES[q], Toast.LENGTH_SHORT).show();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (player != null) player.setPlayWhenReady(false);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        returnLastChannelIndex();
        handler.removeCallbacksAndMessages(null);   // cancel pending retry/finish
        if (player != null) {
            player.release();
            player = null;
        }
    }
}
