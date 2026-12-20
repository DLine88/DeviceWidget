package com.zhaojq.widget;

import com.google.gson.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** 只保存用户偏好。设备在线状态每次重新采集，避免启动时显示已拔出的设备。 */
final class Settings {
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    static final Path DIR = Path.of(System.getenv("APPDATA"), "DeviceWidget");
    private static final Path FILE = DIR.resolve("settings.json");
    Placement mainScreen = new Placement();
    Placement audioScreen = new Placement();
    double x = 70, y = 90;
    int scale = 100;
    int opacity = 62;
    String theme = "烟灰";
    boolean detached;
    boolean showMixer;
    double audioX = 400, audioY = 90;
    int audioScale = 100;
    int version;
    String layout = "桌面";
    String playback, recording;
    boolean pinned, locked; // pinned 用于读取旧版置顶偏好
    String layer = "桌面层";
    boolean showRuntime = true;
    static final List<String> LAYERS = List.of("桌面层", "普通窗口", "始终置顶");
    List<String> order = new ArrayList<>();
    Map<String, String> aliases = new HashMap<>();
    Map<String, Boolean> visibility = new HashMap<>();

    // 读取旧配置里不同连接方式的 ID，优先沿用已有排序最靠前的那一项。
    // 实际采样仍使用物理接口 ID，不能把接收器的电量直接套到蓝牙上。
    Device preferences(Device device) {
        String name = device.name().toUpperCase(Locale.ROOT);
        boolean keyboard = name.contains("FALCHION RX LOW PROFILE") || device.id().contains(Batteries.ROG);
        boolean mouse = name.contains("G502 X PLUS");
        if (!keyboard && !mouse) return device;
        String key = keyboard ? "model:falchion-rx-lp" : "model:g502-x-plus";
        String receiver = keyboard ? Batteries.ROG : Batteries.LOGI;
        String wired = keyboard ? Batteries.FALCHION_USB : Batteries.G502_USB;
        for (String id : List.copyOf(order)) {
            if (id.equals(key) || id.equals(device.id()) || id.contains(receiver) || id.contains(wired)) {
                if (!order.contains(key)) order.add(order.indexOf(id), key);
                if (aliases.containsKey(id)) aliases.putIfAbsent(key, aliases.get(id));
                if (visibility.containsKey(id)) visibility.putIfAbsent(key, visibility.get(id));
                if (!id.equals(key)) {
                    order.remove(id);
                    aliases.remove(id);
                    visibility.remove(id);
                }
            }
        }
        return new Device(key, device.name(), device.type(), device.link(), device.battery(),
                device.charging(), device.readAt(), device.waiting(), device.ears(), device.inferred(), device.hours(), device.source());
    }

    boolean visible(Device device) {
        boolean internal = device.id().startsWith("ACPI") || device.id().contains("VID_048D&PID_C103");
        return visibility.getOrDefault(device.id(), !internal);
    }

    static Settings load() throws IOException {
        Files.createDirectories(DIR);
        if (!Files.exists(FILE)) return new Settings();
        try {
            Settings s = JSON.fromJson(Files.readString(FILE), Settings.class);
            if (s == null || s.order == null || s.aliases == null || s.visibility == null || s.layout == null)
                throw new JsonParseException("配置字段缺失");
            if (s.pinned) s.layer = "始终置顶";
            s.pinned = false;
            if (s.layer == null || !LAYERS.contains(s.layer)) s.layer = "桌面层";
            if (s.mainScreen == null) s.mainScreen = new Placement();
            if (s.audioScreen == null) s.audioScreen = new Placement();
            s.scale = Math.max(50, Math.min(250, s.scale));
            if (s.version == 0) {
                if (s.opacity == 94) s.opacity = 62;
                if ("纵向".equals(s.layout)) s.layout = "极简";
            }
            s.audioScale = Math.max(50, Math.min(250, s.audioScale));
            if (s.version < 2) {
                s.layout = "桌面";
                s.theme = "烟灰";
            }
            s.opacity = Math.max(0, Math.min(100, s.opacity));
            return s;
        } catch (JsonParseException error) {
            throw new IOException("请检查配置文件 " + FILE, error);
        }
    }

    void save() throws IOException {
        // 先完整写入临时文件，替换失败时旧配置仍然可读。
        version = 2;
        Path temp = Files.writeString(DIR.resolve("settings.tmp"), JSON.toJson(this));
        Files.move(temp, FILE, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }
}





