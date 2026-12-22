package com.faizi.tvchannels;

import org.junit.Test;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;
import static org.junit.Assert.*;

/**
 * Unit test cho logic lịch cập nhật (02:15 sáng Asia/Ho_Chi_Minh)
 */
public class UpdateScheduleTest {

    @Test
    public void testShouldUpdateNeverUpdated() {
        // Chưa từng cập nhật → phải cập nhật
        assertTrue("Should update when lastUpdate = 0",
                shouldUpdate(0, 0, System.currentTimeMillis()));
    }

    @Test
    public void testShouldUpdateAfter24Hours() {
        long now = System.currentTimeMillis();
        long yesterday = now - (25 * 60 * 60 * 1000L);  // 25 giờ trước
        assertTrue("Should update after 24+ hours",
                shouldUpdate(yesterday, 0, now));
    }

    @Test
    public void testShouldNotUpdateWithin24Hours() {
        long now = System.currentTimeMillis();
        long recent = now - (10 * 60 * 60 * 1000L);  // 10 giờ trước
        assertFalse("Should NOT update within 24 hours",
                shouldUpdate(recent, 0, now));
    }

    @Test
    public void testShouldNotUpdateRecentFail() {
        long now = System.currentTimeMillis();
        long lastUpdate = now - (25 * 60 * 60 * 1000L);  // 25 giờ trước
        long lastFail = now - (10 * 60 * 1000L);  // 10 phút trước (thất bại gần đây)
        assertFalse("Should NOT update if failed < 30 min ago",
                shouldUpdate(lastUpdate, lastFail, now));
    }

    @Test
    public void testShouldUpdateAfter0215VN() {
        // Giả lập: hôm nay là 23/12/2026, giờ 03:00 sáng VN, lần cập nhật cuối là hôm qua
        Calendar now = Calendar.getInstance(TimeZone.getTimeZone("Asia/Ho_Chi_Minh"));
        now.set(2026, Calendar.DECEMBER, 23, 3, 0, 0);  // 03:00 sáng

        Calendar yesterday = (Calendar) now.clone();
        yesterday.add(Calendar.DAY_OF_MONTH, -1);  // Hôm qua

        String todayStr = new SimpleDateFormat("yyyyMMdd", Locale.US).format(now.getTime());
        String yesterdayStr = new SimpleDateFormat("yyyyMMdd", Locale.US).format(yesterday.getTime());

        assertTrue("Should update after 02:15 and day changed",
                shouldUpdateWithDay(yesterday.getTimeInMillis(), 0, now, yesterdayStr));
    }

    @Test
    public void testShouldNotUpdateBefore0215VN() {
        // Giả lập: hôm nay là 23/12/2026, giờ 01:30 sáng VN, lần cập nhật cuối là hôm qua
        Calendar now = Calendar.getInstance(TimeZone.getTimeZone("Asia/Ho_Chi_Minh"));
        now.set(2026, Calendar.DECEMBER, 23, 1, 30, 0);  // 01:30 sáng

        Calendar yesterday = (Calendar) now.clone();
        yesterday.add(Calendar.DAY_OF_MONTH, -1);

        String todayStr = new SimpleDateFormat("yyyyMMdd", Locale.US).format(now.getTime());
        String yesterdayStr = new SimpleDateFormat("yyyyMMdd", Locale.US).format(yesterday.getTime());

        assertFalse("Should NOT update before 02:15",
                shouldUpdateWithDay(yesterday.getTimeInMillis(), 0, now, yesterdayStr));
    }

    // ---- Helper methods mirroring PlaylistUpdater logic ----

    private boolean shouldUpdate(long lastUpdateMs, long lastFailMs, long nowMs) {
        final long UPDATE_INTERVAL_MS = 24 * 60 * 60 * 1000L;
        final long MIN_RETRY_INTERVAL_MS = 30 * 60 * 1000L;

        if (lastUpdateMs == 0) {
            return true;
        }

        if (lastFailMs > lastUpdateMs && (nowMs - lastFailMs) < MIN_RETRY_INTERVAL_MS) {
            return false;
        }

        if ((nowMs - lastUpdateMs) > UPDATE_INTERVAL_MS) {
            return true;
        }

        return false;
    }

    private boolean shouldUpdateWithDay(long lastUpdateMs, long lastFailMs, Calendar nowCal, String lastUpdateDay) {
        final long UPDATE_INTERVAL_MS = 24 * 60 * 60 * 1000L;
        final long MIN_RETRY_INTERVAL_MS = 30 * 60 * 1000L;
        final int UPDATE_HOUR_VN = 2;
        final int UPDATE_MINUTE_VN = 15;

        long nowMs = nowCal.getTimeInMillis();

        if (lastUpdateMs == 0) {
            return true;
        }

        if (lastFailMs > lastUpdateMs && (nowMs - lastFailMs) < MIN_RETRY_INTERVAL_MS) {
            return false;
        }

        if ((nowMs - lastUpdateMs) > UPDATE_INTERVAL_MS) {
            return true;
        }

        // Kiểm tra 02:15 sáng Asia/Ho_Chi_Minh
        try {
            String todayStr = new SimpleDateFormat("yyyyMMdd", Locale.US).format(nowCal.getTime());

            if (!todayStr.equals(lastUpdateDay)) {
                int hour = nowCal.get(Calendar.HOUR_OF_DAY);
                int minute = nowCal.get(Calendar.MINUTE);
                if (hour > UPDATE_HOUR_VN || (hour == UPDATE_HOUR_VN && minute >= UPDATE_MINUTE_VN)) {
                    return true;
                }
            }
        } catch (Exception e) {
            // Ignore parsing error
        }

        return false;
    }
}
