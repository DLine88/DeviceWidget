package com.zhaojq.widget;

import java.io.IOException;
import java.nio.file.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Pattern;

/** 仅开发排查时启用。比较归并后的设备快照，避免每轮采样都记录相同设备。 */
final class DeviceLog {
    private static final Pattern MODEL = Pattern.compile("VID_[0-9A-F]{4}&PID_[0-9A-F]{4}");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");
    private final Path directory;
    private Map<String, String> previous;
    private LocalDate cleaned;

    DeviceLog(Path directory) { this.directory = directory; }

    void record(List<Device> devices, Map<String, Scanner.Group> groups) {
        if (!Files.isRegularFile(directory.resolve("device-debug.enabled"))) {
            previous = null;
            return;
        }
        try {
            LocalDateTime now = LocalDateTime.now();
            LocalDate date = now.toLocalDate();
            Path logs = directory.resolve("logs");
            if (!date.equals(cleaned)) {
                Files.createDirectories(logs);
                cleanup(logs, date);
                cleaned = date;
            }
            Map<String, String> current = new LinkedHashMap<>();
            List<String> changes = new ArrayList<>();
            List<String> keys = devices.stream().map(DeviceLog::modelKey).toList();
            for (Device device : devices) {
                Scanner.Group group = groups.get(device.id());
                var matcher = MODEL.matcher(device.id());
                String model = matcher.find() ? matcher.group() : group.model;
                // 原始实例路径可能包含蓝牙地址或序列号，仅输出短标识供前后事件关联。
                String entry = "%08x %s | %s | %s | %s | %s | 接口=%s | 蓝牙类别=%04X".formatted(
                        device.id().hashCode(), device.name().replaceAll("\\p{Cntrl}", " "), device.type(), device.link(),
                        model, group.reason, new TreeSet<>(group.classes), group.bluetoothClass);
                String key = modelKey(device);
                if (Collections.frequency(keys, key) > 1) key = device.id();
                current.put(key, entry);
                String old = previous == null ? null : previous.get(key);
                if (previous == null) changes.add("启动快照 " + entry);
                else if (old == null) changes.add("接入 " + entry);
                else if (!old.equals(entry)) changes.add("识别变化 " + old + " -> " + entry);
            }
            if (previous != null) previous.forEach((id, entry) -> {
                if (!current.containsKey(id)) changes.add("移除 " + entry);
            });
            if (!changes.isEmpty()) {
                String prefix = TIME.format(now) + " ";
                Files.write(logs.resolve("devices-" + date + ".log"), changes.stream().map(prefix::concat).toList(),
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            }
            previous = current;
        } catch (IOException | RuntimeException error) {
            System.err.println("写入设备诊断日志失败 " + error);
        }
    }

    // 与组件的型号合并范围一致。实际接口标识仍写在事件里，方便判断连接方式切换。
    private static String modelKey(Device device) {
        if (Scanner.isFalchion(device.name()) || device.id().contains(Batteries.ROG)
                || device.id().contains(Batteries.FALCHION_USB)) return "Falchion";
        if (Scanner.isG502(device.name()) || device.id().contains(Batteries.G502_USB)) return "G502";
        return device.id();
    }

    private void cleanup(Path logs, LocalDate date) throws IOException {
        try (var files = Files.newDirectoryStream(logs, "devices-????-??-??.log")) {
            for (Path path : files) {
                String name = path.getFileName().toString();
                if (name.matches("devices-\\d{4}-\\d{2}-\\d{2}\\.log")
                        && name.substring(8, 18).compareTo(date.minusDays(6).toString()) < 0) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }
}
