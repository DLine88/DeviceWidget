package com.zhaojq.widget;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** 只保存放电统计。时间基线只在本次连续在线期间有效，关机和断开不参与耗电速度计算。 */
final class RuntimeEstimate {
    private static final int LIMIT = 128;
    private static final Gson JSON = new Gson();
    private final Path file;
    private final Map<String, Rate> rates = new LinkedHashMap<>();
    private final Map<String, Interval> active = new HashMap<>();
    private boolean dirty;
    private long retryAfter;

    private static final class Rate {
        double secondsPerPoint;
        int points;
        // 首段可能从某一电量档的中途开始。旧版只记录完整区间，缺少此字段时默认为 false。
        boolean provisional;
    }

    private static final class Interval {
        int level;
        long start, last;
        boolean aligned;

        Interval(int level, long now) {
            this.level = level;
            start = last = now;
        }
    }

    RuntimeEstimate(Path directory) {
        file = directory.resolve("battery-history.json");
        if (!Files.isRegularFile(file)) return;
        try {
            var saved = JSON.fromJson(Files.readString(file), com.google.gson.JsonObject.class);
            if (saved == null) return;
            for (var entry : saved.entrySet()) {
                Rate rate = JSON.fromJson(entry.getValue(), Rate.class);
                if (rate != null && Double.isFinite(rate.secondsPerPoint) && rate.secondsPerPoint > 0 && rate.points > 0)
                    rates.put(entry.getKey(), rate);
                if (rates.size() == LIMIT) break;
            }
        } catch (IOException | JsonParseException error) {
            System.err.println("读取续航历史失败 " + file + " " + error);
        }
    }

    List<Device> update(List<Device> devices, long now) {
        Set<String> current = new HashSet<>();
        List<Device> result = new ArrayList<>(devices.size());
        for (Device device : devices) {
            String key = device.id() + "|" + device.link();
            EarLevels ears = device.ears();
            double hours = -1;
            String source = "本地放电历史";
            if (!device.waiting() && device.battery() != null) {
                if (ears == null) {
                    hours = estimate(key, device.battery(), device.charging(), now, current);
                } else {
                    double left = estimate(key + "|L", ears.left(), false, now, current);
                    double right = estimate(key + "|R", ears.right(), false, now, current);
                    // 双耳小图各自显示本侧的历史。缺少样本时留空，避免借用另一侧的时长。
                    if (ears.dual()) device = device.withEarHours(rounded(left), rounded(right));
                    // 一侧尚未掉电时先显示另一侧的结果，不把未知值 -1 当成最短续航。
                    if (left >= 0 && right >= 0) {
                        hours = Math.min(left, right);
                    } else {
                        hours = Math.max(left, right);
                        source = left >= 0 ? "左耳放电历史" : "右耳放电历史";
                    }
                }
            }
            // 优先保留设备适配器给出的时长，同时学习放电历史，供数据源不可用时回退。
            if (device.hours() != null || hours < 0) result.add(device);
            else result.add(device.withHours(rounded(hours), source));
        }
        active.keySet().retainAll(current);
        if (dirty && now >= retryAfter) save(now);
        return result;
    }

    private static Double rounded(double hours) {
        return hours < 0 ? null : Math.round(hours * 10) / 10.0;
    }

    private double estimate(String key, int level, boolean charging, long now, Set<String> current) {
        if (level < 0 || level > 100) return -1;
        if (!charging) {
            current.add(key);
            Interval interval = active.get(key);
            if (interval == null || now - interval.last > 5000 || now < interval.last || level > interval.level) {
                active.put(key, new Interval(level, now));
            } else {
                interval.last = now;
                if (level < interval.level) learn(key, interval, level, now);
            }
        }
        if (level == 0) return 0;
        Rate rate = rates.get(key);
        if (rate == null) return -1;
        return level * rate.secondsPerPoint / 3600;
    }

    private void learn(String key, Interval interval, int level, long now) {
        int drop = interval.level - level;
        double seconds = (now - interval.start) / 1000.0;
        // 无历史时，首次有效下降就给出初值。重新连接后的首段只覆盖未知值，
        // 避免把连接前已经消耗的部分电量也算到这段短时间内，拉低已有预测。
        Rate rate = rates.get(key);
        if (drop <= 10 && seconds >= 15 * drop && (interval.aligned || rate == null)) {
            if (rate == null) {
                rate = new Rate();
                rates.put(key, rate);
            }
            // 耳机可能每次跳 5%，按实际下降的百分点折算。首个完整区间替换初值。
            double observed = seconds / drop;
            if (rate.points == 0 || rate.provisional) {
                rate.secondsPerPoint = observed;
                rate.points = drop;
            } else {
                rate.secondsPerPoint = .7 * rate.secondsPerPoint + .3 * observed;
                rate.points = Math.min(100, rate.points + drop);
            }
            rate.provisional = !interval.aligned;
            if (rates.size() > LIMIT) rates.remove(rates.keySet().iterator().next());
            dirty = true;
        }
        interval.aligned = drop <= 10;
        interval.start = now;
        interval.level = level;
    }

    private void save(long now) {
        try {
            Path temp = Files.writeString(file.resolveSibling("battery-history.tmp"), JSON.toJson(rates));
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            dirty = false;
        } catch (IOException error) {
            retryAfter = now + 60000;
            System.err.println("保存续航历史失败 " + file + " " + error);
        }
    }
}
