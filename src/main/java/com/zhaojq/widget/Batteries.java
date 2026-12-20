package com.zhaojq.widget;

import org.hid4java.jna.HidApi;
import org.hid4java.jna.HidDeviceStructure;
import java.util.*;
import java.util.concurrent.*;

/** 只向已知接收器的厂商接口发电量查询。所有句柄在一次采样内关闭。 */
final class Batteries {
    record Reading(int percent, boolean charging, int reportPeriod) {
        Reading(int percent, boolean charging) { this(percent, charging, 0); }
    }
    private final RedmiDongleBattery redmi = new RedmiDongleBattery();
    private LogitechPower logitechPower;
    private boolean initialized;
    private int softwareId = 7;
    private synchronized int nextSoftwareId() {
        softwareId = softwareId % 15 + 1;
        return softwareId;
    }
    static final String LOGI = "VID_046D&PID_C547";
    static final String ROG = "VID_0B05&PID_1ACE";
    static final String G502_USB = "VID_046D&PID_C095";
    static final String FALCHION_USB = "VID_0B05&PID_1B04";

    private final Map<String, Sample> samples = new HashMap<>();

    // 缓存按真实接口隔离。连续两次未收到回复时保留显示，第三次才撤销无线在线状态。
    static final class Sample {
        Reading reading;
        EarLevels ears;
        long readAt;
        int misses, batteryFailures;
        boolean online, waiting;

        void accept(Reading result, boolean answered, boolean mouseReceiver) {
            if (result != null || answered) {
                online = true;
                waiting = false;
                misses = 0;
                if (result != null) {
                    reading = result;
                    readAt = System.currentTimeMillis();
                    batteryFailures = 0;
                } else if (++batteryFailures >= 3) {
                    // 功能查询仍有回应，只清除过期电量，保留在线状态。
                    reading = null;
                }
            } else if (++misses >= 3) {
                // 保留本次插入后确实应答过的鼠标，避免休眠时卡片闪烁。
                waiting = mouseReceiver && (online || waiting);
                online = false;
                if (!waiting) reading = null;
                ears = null;
            }
        }
    }

    // 每种型号最多一个在途任务。超时任务仍负责在 finally 中释放句柄，下一轮读取其结果。
    private record Reply(Reading reading, boolean answered, EarLevels ears) {}
    private final Map<String, Future<Reply>> pending = new HashMap<>();
    private final Map<Integer, Map<Integer, String>> pathCache = new ConcurrentHashMap<>();
    private final ExecutorService probes = Executors.newFixedThreadPool(2, task -> {
        Thread thread = new Thread(task, "hid-probe");
        thread.setDaemon(true);
        return thread;
    });

    void invalidatePaths() { pathCache.clear(); }
    void close() { probes.shutdownNow(); }

    void sample(Collection<Scanner.Group> groups, boolean interactive) {
        List<String> present = groups.stream().map(g -> g.id).toList();
        samples.keySet().retainAll(present);
        pending.keySet().retainAll(present);
        for (String model : List.of(LOGI, ROG, G502_USB, FALCHION_USB, RedmiDongleBattery.MODEL)) {
            var matches = groups.stream().filter(g -> g.id.contains(model)).toList();
            if (matches.size() != 1) {
                matches.forEach(g -> { samples.remove(g.id); pending.remove(g.id); });
                continue;
            }
            var group = matches.get(0);
            if (!initialized) {
                try {
                    HidApi.init();
                    initialized = true;
                } catch (RuntimeException | LinkageError error) {
                    System.err.println("HID 初始化失败 " + error);
                    return;
                }
            }
            // 上轮超过预算的结果只消费一次，同时开始本轮采样，避免慢设备采样周期翻倍。
            Future<Reply> previous = pending.get(group.id);
            if (previous != null && previous.isDone()) collect(group, System.nanoTime());
            pending.computeIfAbsent(group.id, id -> probes.submit(() -> probe(model)));
        }
        // 共用等待预算，避免每个超时设备都把其他设备推迟一轮。
        long deadline = System.nanoTime() + (interactive ? 180_000_000L : 4_000_000_000L);
        for (var group : groups) {
            if (!pending.containsKey(group.id)) continue;
            collect(group, deadline);
            Sample state = samples.get(group.id);
            group.connected = state.online;
            group.waiting = state.waiting;
            if (state.ears != null) {
                group.ears = state.ears;
                group.readAt = state.readAt;
            }
            if (state.reading != null) {
                group.battery = state.reading.percent();
                group.charging = !state.waiting && state.reading.charging();
                group.readAt = state.readAt;
                if (state.reading.reportPeriod() > 0 && !state.waiting && Scanner.isG502(group.name)) {
                    if (logitechPower == null) {
                        logitechPower = new LogitechPower(java.nio.file.Path.of(System.getenv("ProgramData"), "LGHUB"));
                    }
                    group.vendorHours = logitechPower.hours(state.reading.reportPeriod(), group.battery);
                }
            }
        }
    }

    private void collect(Scanner.Group group, long deadline) {
        Future<Reply> query = pending.get(group.id);
        if (query == null) return;
        Sample state = samples.computeIfAbsent(group.id, id -> new Sample());
        try {
            Reply reply = query.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            pending.remove(group.id);
            if (reply.ears() != null) {
                // 仓盖关闭后只保留最近一次仓读数和原时间，左右耳每次完全替换。
                state.ears = reply.ears().withCachedCase(state.ears);
                state.readAt = System.currentTimeMillis();
            }
            state.accept(reply.reading(), reply.answered(), group.id.contains(LOGI));
        } catch (TimeoutException timeout) {
            // 迟到的结果留到下一轮，仅在真正收到失败应答时累计失败次数。
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return;
        } catch (ExecutionException error) {
            pending.remove(group.id);
            state.accept(null, false, group.id.contains(LOGI));
            System.err.println(group.name + " 电量查询失败 " + error.getCause());
        }
    }

    private Reply probe(String model) {
        // 工作线程只操作独立结果，设备树由扫描线程独占。
        if (model.equals(RedmiDongleBattery.MODEL)) {
            String path = paths(0x2717, 0x50b0).get(RedmiDongleBattery.CHANNEL);
            EarLevels ears = redmi.read(path);
            if (ears == null) pathCache.remove(0x50b0);
            return new Reply(null, ears != null, ears);
        }
        var response = new Scanner.Group(model);
        Reading reading = switch (model) {
            case LOGI -> logitech(response, 0xc547, (byte) 1);
            case G502_USB -> logitech(response, 0xc095, (byte) 0xff);
            case FALCHION_USB -> wiredKeyboard();
            default -> asus();
        };
        if (reading == null && !response.connected) {
            int product = switch (model) {
                case LOGI -> 0xc547;
                case G502_USB -> 0xc095;
                case FALCHION_USB -> 0x1b04;
                default -> 0x1ace;
            };
            pathCache.remove(product);
        }
        return new Reply(reading, response.connected, null);
    }

    // Falchion 有线模式的 12 01 数据帧不含 OMNI 的报告号前缀，电量在下标 10。
    private Reading wiredKeyboard() {
        String path = paths(0x0b05, 0x1b04).get(0xff000001);
        if (path == null) return null;
        var link = HidApi.open(path);
        if (link == null) return null;
        try {
            byte[] request = new byte[64];
            request[0] = 0x12;
            request[1] = 1;
            if (HidApi.write(link, request, request.length, (byte) 0) < 0) return null;
            byte[] data = new byte[65];
            int count = HidApi.read(link, data, 300);
            int start = data[0] == 0 ? 1 : 0;
            if (count <= start + 10 || data[start] != 0x12 || data[start + 1] != 1) return null;
            if (data[start + 5] == (byte) 0xff && data[start + 6] == (byte) 0xaa) return null;
            int level = Byte.toUnsignedInt(data[start + 10]);
            return level > 0 && level <= 100 ? new Reading(level, data[start + 8] == 1) : null;
        } finally { HidApi.close(link); }
    }

    private Map<Integer,String> paths(int vendor, int product) {
        var cached = pathCache.get(product);
        if (cached != null) return cached;
        Map<Integer,String> result = new LinkedHashMap<>();
        var first = HidApi.enumerateDevices(vendor, product);
        if (first == null) return result;
        try {
            for (var entry = first; entry != null; entry = entry.next) {
                int page = Short.toUnsignedInt(entry.usage_page);
                if (page >= 0xff00) result.put(page << 16 | Short.toUnsignedInt(entry.usage), entry.path);
            }
        } finally { HidApi.freeEnumeration(first); }
        if (!result.isEmpty()) pathCache.put(product, result);
        return result;
    }

    private Reading logitech(Scanner.Group group, int product, byte address) {
        var paths = paths(0x046d, product);
        String path = paths.get(0xff000002);
        if (path == null) return null;
        var link = HidApi.open(path);
        if (link == null) return null;
        try {
            // G502 X 接收器使用槽 1，USB 直连地址为 FF。HID++ 功能号必须先换成当前设备的功能索引。
            for (int feature : new int[]{0x1004, 0x1000}) {
                byte[] index = query(link, address, 0, 0, feature);
                // 超时不代表功能不支持。只有明确返回索引 0 才能降级到 1000。
                // 否则迟到的 1004 索引会让功能 0 读到能力位 0F 0F 01，被误解为 15% 充电中。
                if (index == null) return null;
                // 槽位能回答功能查询就证明设备在线，即使电量暂时不可读也保留鼠标卡片。
                group.connected = true;
                if (index[4] == 0) continue;
                byte[] reply = query(link, address, index[4], feature == 0x1004 ? 1 : 0, 0);
                if (reply == null) return null;
                int percent = Byte.toUnsignedInt(reply[4]);
                if (percent <= 0 || percent > 100) return null;
                int period = 0;
                if (product == 0xc547) {
                    // 0x8060 的查询返回当前回报间隔（毫秒）。可选读数超时仍交付已取得的电量。
                    byte[] rate = query(link, address, 0, 0, 0x8060, 60);
                    if (rate != null && rate[4] != 0) {
                        byte[] value = query(link, address, rate[4], 1, 0, 60);
                        if (value != null) period = Byte.toUnsignedInt(value[4]);
                    }
                }
                return new Reading(percent, reply[6] == 1 || reply[6] == 2, period);
            }
            return null;
        } finally { HidApi.close(link); }
    }

    private byte[] query(HidDeviceStructure link, byte address, int index, int function, int parameter) {
        return query(link, address, index, function, parameter, 1200);
    }

    private byte[] query(HidDeviceStructure link, byte address, int index, int function, int parameter, int timeout) {
        byte[] request = new byte[19];
        request[0] = address;
        request[1] = (byte) index;
        // 低四位为非零软件标记。逐条更换，避免接收器唤醒后迟到的回复匹配下一条请求。
        request[2] = (byte) (function << 4 | nextSoftwareId());
        request[3] = (byte) (parameter >> 8);
        request[4] = (byte) parameter;
        if (HidApi.write(link, request, request.length, (byte) 0x11) < 0) return null;
        byte[] reply = new byte[20];
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout);
        while (System.nanoTime() < end) {
            int count = HidApi.read(link, reply, Math.min(timeout, 80));
            if (count < 0) break;
            if (matchesReply(request, reply, count)) return reply;
        }
        return null;
    }

    static boolean matchesReply(byte[] request, byte[] reply, int count) {
        return count >= 7 && reply[0] == 0x11 && reply[1] == request[0]
                && reply[2] == request[1] && reply[3] == request[2];
    }

    // OMNI 的 MI_02/Col02 是键盘接口。Falchion 的独立接收器和 OMNI 的报告格式不同。
    private Reading asus() {
        var paths = paths(0x0b05, 0x1ace);
        for (var entry : paths.entrySet()) {
            int page = entry.getKey() >>> 16;
            if (page != 0xff00 || !entry.getValue().toLowerCase(Locale.ROOT).contains("mi_02&col02")) continue;
            var link = HidApi.open(entry.getValue());
            if (link == null) continue;
            try {
                byte[] request = new byte[63];
                request[0] = 0x12;
                request[1] = 0x01; // OMNI 键盘槽使用报告 2，报告 3 属于鼠标槽
                if (HidApi.write(link, request, request.length, (byte) 2) < 0) continue;
                byte[] response = new byte[64];
                int count = HidApi.read(link, response, 300);
                if (count >= 10 && response[0] == 2 && response[1] == 0x12 && response[2] == 1
                        && response[6] > 0 && response[6] <= 100) return new Reading(response[6], response[9] == 1);
            } finally { HidApi.close(link); }
        }
        return null;
    }
}





