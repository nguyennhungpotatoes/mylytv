package com.faizi.tvchannels;

import java.util.ArrayList;
import java.util.List;

/**
 * Bộ nhớ dùng chung (in-process) giữa MainActivity và PlayerActivity.
 * Dùng để truyền danh sách kênh đang hiển thị và chỉ số kênh đang xem,
 * thay vì nhét cả danh sách vào Intent Bundle (giới hạn ~1MB, dễ TransactionTooLarge).
 * Chỉ tồn tại trong cùng một tiến trình ứng dụng — đủ cho app này.
 */
public final class ChannelSession {

    private ChannelSession() {}   // không cho khởi tạo

    /** Snapshot danh sách kênh đang hiển thị tại thời điểm mở player. */
    public static final List<Channel> channels = new ArrayList<>();

    /** Chỉ số (trong danh sách trên) của kênh đang xem; -1 = chưa xem kênh nào. */
    public static int index = -1;

    /** Cập nhật danh sách + chỉ số trước khi mở PlayerActivity. */
    public static void open(List<Channel> shown, int position) {
        channels.clear();
        if (shown != null) channels.addAll(shown);
        index = position;
    }

    /** Ghi lại chỉ số kênh đang xem (gọi từ PlayerActivity khi chuyển kênh / thoát). */
    public static void setCurrent(int position) {
        index = position;
    }

    /** Xoá sạch trạng thái (gọi khi danh sách kênh được nạp lại hoàn toàn). */
    public static void reset() {
        channels.clear();
        index = -1;
    }
}
