package com.zhaojq.widget;

import java.util.Arrays;
import java.util.HexFormat;
import java.util.concurrent.TimeUnit;
import org.hid4java.jna.HidApi;

/** Redmi 闪联器 2717:50B0 的设备信息查询。每次查询独占句柄和组包缓冲。 */
final class RedmiDongleBattery {
    static final String MODEL = "VID_2717&PID_50B0";
    static final int CHANNEL = 0xff880001; // Usage Page FF88、Usage 1
    private static final int REPORT_SIZE = 64;
    // RCSP: 帧头、请求标志、设备信息命令、长度、序号、字段掩码、帧尾。跳过较长的设备名。
    private static final byte[] REQUEST = HexFormat.of().parseHex("fedcbac402000500fffffffeef");
    private byte sequence;

    EarLevels read(String path) {
        if (path == null) return null;
        var link = HidApi.open(path);
        if (link == null) return null;
        try {
            byte[] request = Arrays.copyOf(REQUEST, REPORT_SIZE - 1);
            byte serial = ++sequence;
            request[7] = serial;
            if (HidApi.write(link, request, request.length, (byte) 0x86) != REPORT_SIZE) return null;
            byte[] report = new byte[REPORT_SIZE];
            Response response = new Response(serial);
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(300);
            while (!Thread.currentThread().isInterrupted()) {
                int remaining = (int) TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
                if (remaining <= 0) break;
                int count = HidApi.read(link, report, remaining);
                if (count <= 0) break;
                EarLevels levels = response.accept(report, count);
                if (levels != null) return levels;
            }
            return null;
        } finally {
            HidApi.close(link);
        }
    }

    static final class Response {
        private final byte serial;
        private final byte[] frame = new byte[1024];
        private int size;
        private int end;

        Response(byte serial) { this.serial = serial; }

        EarLevels accept(byte[] report, int count) {
            if (count < 2 || count > REPORT_SIZE || count > report.length || report[0] != (byte) 0x87) return null;
            // 每个 HID 分包都有报告号。新的帧头会结束上一条未完成的回复。
            if (count >= 4 && report[1] == -2 && report[2] == -36 && report[3] == -70) {
                size = 0;
                if (count < 10 || report[4] != 4 || report[5] != 2 || report[8] != 0 || report[9] != serial) return null;
                end = 7 + ((report[6] & 255) << 8) + (report[7] & 255);
                if (end < 14 || end >= frame.length) return null;
            } else if (size == 0) return null;
            int copied = Math.min(count - 1, end + 1 - size);
            System.arraycopy(report, 1, frame, size, copied);
            size += copied;
            // Windows 有时只交付第一个 64 字节报告。仅消费完整字段，不用零填充缺失字节。
            int available = size;
            if (size > end) {
                size = 0;
                if (frame[end] != (byte) 0xef) return null;
            }
            for (int pos = 9; pos < end; ) {
                if (pos >= available) return null;
                int length = Byte.toUnsignedInt(frame[pos]); // 长度包含类型字节
                int next = pos + 1 + length;
                if (length == 0 || next > end) {
                    size = 0;
                    return null;
                }
                if (next > available) return null;
                if (frame[pos + 1] == 7 && length == 4) {
                    int box = decode(frame[pos + 4]);
                    return new EarLevels(decode(frame[pos + 2]), decode(frame[pos + 3]), box,
                            box < 0 ? 0 : System.currentTimeMillis());
                }
                pos = next;
            }
            return null;
        }

        // 高位保留充电标记。FF 和非法百分比均为未知，不能变成 0% 或充电中。
        private static int decode(byte raw) {
            return (raw & 0x7f) <= 100 ? Byte.toUnsignedInt(raw) : -1;
        }
    }
}
