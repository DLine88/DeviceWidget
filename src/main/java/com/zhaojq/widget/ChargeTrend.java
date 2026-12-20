package com.zhaojq.widget;

import java.util.*;
import java.util.concurrent.TimeUnit;

/** 独立充电器不会在电脑生成 USB 节点。只依据同一次蓝牙连接内的连续上升推断。 */
final class ChargeTrend {
    private static final long FIRST_GAP = TimeUnit.MINUTES.toNanos(10);
    private static final long MIN_HOLD = TimeUnit.SECONDS.toNanos(30);
    private static final long MAX_HOLD = TimeUnit.MINUTES.toNanos(3);
    private final Map<String, Sample> history = new HashMap<>();

    private static final class Sample {
        int level, rises;
        long lastRise, hold;

        Sample(int level) { this.level = level; }

        boolean update(int current, long now) {
            long gap = now - lastRise;
            if (current < level || gap >= FIRST_GAP) rises = 0;
            if (current > level) {
                // 连续两次涨电后，以最近涨电间隔的两倍作为有效期，容忍偶尔漏报。
                if (rises > 0) hold = Math.max(MIN_HOLD, Math.min(MAX_HOLD, gap * 2));
                lastRise = now;
                rises = Math.min(2, rises + 1);
            }
            level = current;
            return rises >= 2 && now - lastRise < hold;
        }
    }

    List<Device> apply(List<Device> devices, long now, boolean wiredFalchion) {
        Set<String> active = new HashSet<>();
        List<Device> result = new ArrayList<>();
        for (Device d : devices) {
            if (d.link().equals("蓝牙") && d.type().equals("键盘") && d.battery() != null
                    && !(wiredFalchion && Scanner.isFalchion(d.name()))
                    && d.battery() < 100 && !d.charging() && !d.waiting()) {
                active.add(d.id());
                int level = d.battery();
                Sample sample = history.computeIfAbsent(d.id(), id -> new Sample(level));
                if (sample.update(d.battery(), now)) {
                    d = new Device(d.id(), d.name(), d.type(), d.link(), d.battery(), true, d.readAt(), false, null, true);
                }
            }
            result.add(d);
        }
        history.keySet().retainAll(active);
        return result;
    }
}
