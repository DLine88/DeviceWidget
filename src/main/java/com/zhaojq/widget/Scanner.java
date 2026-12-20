package com.zhaojq.widget;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.ptr.IntByReference;
import java.util.*;
import java.util.regex.Pattern;
import static com.zhaojq.widget.ConfigManager.*;
import static com.zhaojq.widget.Batteries.*;

/** 仅在单个采集线程中执行。一次遍历归并复合设备，遍历完成后再决定展示类型。 */
final class Scanner implements AutoCloseable {
    private static final String DEVICE = "a45c254e-df1c-4efd-8020-67d146a850e0";
    private static final Memory CLASS = key(DEVICE, 9);
    private static final Memory FRIENDLY = key(DEVICE, 14);
    private static final Memory PRODUCT = key("540b947e-8b40-45bc-a8a2-6a0b894cbda2", 4);
    private static final Memory CONNECTED = key("83da6326-97a6-4088-9453-a1923f573b29", 15);
    private static final Memory BATTERY = key("104ea319-6ee2-4701-bd47-8ddbf425bbe5", 2);
    private static final Memory BT_CLASS = key("2bd67d8b-8beb-48d5-87e0-6cda3428040a", 10);
    private static final Pattern USB = Pattern.compile("USB\\\\VID_[0-9A-F]{4}&PID_[0-9A-F]{4}\\\\.+");
    private static final Pattern BT = Pattern.compile("BTH(?:ENUM|LE)\\\\DEV_([0-9A-F]{12})\\\\.*");
    private static final Pattern SERVICE = Pattern.compile("BTHENUM\\\\.+&([0-9A-F]{12})_C[0-9A-F]+$");
    private record Source(int node, Group group, boolean root, boolean lowEnergy, boolean handsFree) {}
    private final List<Source> sources = new ArrayList<>();
    private long nextDiscovery;
    private final Map<String, Group> groups = new LinkedHashMap<>();
    private final IntByReference type = new IntByReference();
    private final IntByReference length = new IntByReference();
    private final char[] idBuffer = new char[256];
    private final Memory buffer = new Memory(4096);

    private static final Pattern BLE_MODEL = Pattern.compile("VID&[0-9A-F]{2}([0-9A-F]{4})_PID&([0-9A-F]{4})");
    private final ChargeTrend trend = new ChargeTrend();
    private final Batteries batteries = new Batteries();

    void logDevices(DeviceLog log, List<Device> devices) {
        log.record(devices, groups);
    }

    List<Device> scan() { return scan(true, false); }

    List<Device> scan(boolean discover, boolean interactive) {
        long now = System.nanoTime();
        if (discover || now >= nextDiscovery || groups.isEmpty()) {
            IntByReference root = new IntByReference();
            int code = API.CM_Locate_DevNodeW(root, null, 0);
            if (code != 0) throw new IllegalStateException("读取设备树失败，CONFIGRET=" + code);
            groups.clear();
            sources.clear();
            batteries.invalidatePaths();
            walk(root.getValue(), null, false);
            nextDiscovery = now + 30_000_000_000L;
        }
        // 仅复用静态属性。移除、离线或电量属性失效时，上一轮的值必须失效。
        for (Group group : groups.values()) {
            group.connected = group.leConnected = group.classicConnected = false;
            group.charging = group.waiting = false;
            group.battery = group.leBattery = group.classicBattery = group.handsFreeBattery = null;
            group.vendorHours = null;
            group.ears = null;
            group.readAt = 0;
        }
        for (Source source : sources) {
            Group group = source.group();
            if (source.root()) {
                int connected = number(source.node(), CONNECTED);
                if (connected < 0) nextDiscovery = 0;
                if (source.lowEnergy()) group.leConnected |= connected > 0;
                else group.classicConnected |= connected > 0;
                group.connected |= connected > 0;
            }
            int level = number(source.node(), BATTERY);
            if (level < 0 || level > 100) continue;
            if (!group.id.startsWith("BT:")) group.battery = level;
            else if (source.lowEnergy()) group.leBattery = level;
            else if (source.handsFree()) group.handsFreeBattery = level;
            else group.classicBattery = level;
            group.readAt = System.currentTimeMillis();
        }
        batteries.sample(groups.values(), interactive);
        return snapshot();
    }

    @Override public void close() { batteries.close(); }

    List<Device> snapshot() {
        // 本机配对记录只用来补充名称。离线蓝牙电量可能已过期，不能套到接收器上。
        for (Group group : groups.values()) {
            if (group.id.contains(ROG) && group.battery != null) {
                group.name = pairedName("ROG FALCHION RX LOW PROFILE", "ROG OMNI 键盘");
            } else if (group.id.contains(RedmiDongleBattery.MODEL)) {
                // 本机确认的闪联器型号。蓝牙配对记录可能属于另一副耳机。
                group.name = "REDMI Buds 6 Pro 电竞版";
            }
        }
        List<Device> devices = visibleDevices(groups.values());
        boolean direct = groups.values().stream().anyMatch(g -> g.id.contains(FALCHION_USB) && g.battery != null);
        return trend.apply(devices, System.nanoTime(), direct);
    }

    static List<Device> visibleDevices(Collection<Group> groups) {
        List<Device> devices = groups.stream().map(Group::device).filter(Objects::nonNull).toList();
        // 只合并本机已知型号的连接方式，其他键盘和鼠标仍可同时出现。
        var wired = devices.stream().filter(d -> d.id().contains(FALCHION_USB)).toList();
        boolean wiredMouse = devices.stream().anyMatch(d -> d.id().contains(G502_USB));
        long bluetoothCount = devices.stream().filter(d -> d.link().equals("蓝牙") && isFalchion(d.name())).count();
        boolean btKeyboard = bluetoothCount > 0;
        boolean btMouse = devices.stream().anyMatch(d -> d.link().equals("蓝牙") && isG502(d.name()));
        boolean combine = bluetoothCount == 1 && wired.size() == 1;
        return devices.stream().filter(d -> {
            // 蓝牙仍在传输时，插上充电线也保留蓝牙卡片。
            if (combine && d.id().contains(FALCHION_USB)) return false;
            if (d.id().contains(ROG)) return wired.isEmpty() && !btKeyboard;
            if (d.id().contains(LOGI) && (isG502(d.name()) || d.name().equalsIgnoreCase("LIGHTSPEED Receiver"))) return !(wiredMouse || btMouse);
            if (d.link().equals("蓝牙")) {
                if (isG502(d.name())) return !wiredMouse;
            }
            return true;
        }).map(d -> {
            // 唯一匹配时才使用有线接口的直接充电读数，保留实际蓝牙连接标识。
            if (combine && wired.get(0).battery() != null && d.link().equals("蓝牙") && isFalchion(d.name())) {
                Device usb = wired.get(0);
                return new Device(d.id(), d.name(), d.type(), d.link(), usb.battery(), usb.charging(), usb.readAt(), false);
            }
            return d;
        }).toList();
    }

    static boolean isFalchion(String name) {
        return name.toUpperCase(Locale.ROOT).contains("FALCHION RX LOW PROFILE");
    }

    static boolean isG502(String name) {
        return name.toUpperCase(Locale.ROOT).contains("G502 X PLUS");
    }

    private String pairedName(String expected, String fallback) {
        return groups.values().stream().anyMatch(g -> g.id.startsWith("BT:") && expected.equalsIgnoreCase(g.name))
                ? expected : fallback;
    }

    private void walk(int node, Group owner, boolean lowEnergy) {
        if (API.CM_Get_Device_IDW(node, idBuffer, idBuffer.length, 0) != 0) return;
        String id = Native.toString(idBuffer).toUpperCase(Locale.ROOT);
        var bluetooth = BT.matcher(id);
        var service = SERVICE.matcher(id);
        if (USB.matcher(id).matches() || id.startsWith("ACPI\\") && "Keyboard".equalsIgnoreCase(text(node, CLASS))) {
            owner = groups.computeIfAbsent(id, Group::new);
            owner.name = text(node, PRODUCT);
        } else if (bluetooth.matches()) {
            owner = groups.computeIfAbsent("BT:" + bluetooth.group(1), Group::new);
            owner.name = text(node, FRIENDLY);
            lowEnergy = id.startsWith("BTHLE");
            owner.bluetoothClass = Math.max(owner.bluetoothClass, number(node, BT_CLASS));
        } else if (service.matches()) {
            // 经典蓝牙的免提服务可能是同级节点，在遇到设备本体之前就能读到电量。
            lowEnergy = false;
            owner = groups.computeIfAbsent("BT:" + service.group(1), Group::new);
        }
        if (owner != null) {
            String deviceClass = text(node, CLASS);
            if (!deviceClass.isBlank()) owner.classes.add(deviceClass.toLowerCase(Locale.ROOT));
            if (lowEnergy && owner.model.equals("—")) {
                var model = BLE_MODEL.matcher(id);
                if (model.find()) owner.model = "VID_" + model.group(1) + "&PID_" + model.group(2);
            }
            if (owner.name.isBlank() || "USB Receiver".equalsIgnoreCase(owner.name)) {
                String label = text(node, FRIENDLY);
                if (!label.isBlank() && !label.startsWith("HID") && !label.contains("USB Composite")) owner.name = label;
            }
            if (owner.id.startsWith("BT:") || owner.id.contains(RedmiDongleBattery.MODEL)) {
                sources.add(new Source(node, owner, bluetooth.matches(), lowEnergy, id.startsWith("BTHENUM\\{0000111E-")));
            }
        }
        // owner 按值传递：子节点继承当前物理设备，同级节点不会串到上一个外设。
        IntByReference next = new IntByReference();
        if (API.CM_Get_Child(next, node, 0) == 0) {
            do {
                walk(next.getValue(), owner, lowEnergy);
            } while (API.CM_Get_Sibling(next, next.getValue(), 0) == 0);
        }
    }

    private boolean read(int node, Memory key) {
        length.setValue((int) buffer.size());
        return API.CM_Get_DevNode_PropertyW(node, key, type, buffer, length, 0) == 0;
    }

    private String text(int node, Memory key) {
        return read(node, key) && type.getValue() == 18 ? buffer.getWideString(0).strip() : "";
    }

    private int number(int node, Memory key) {
        if (!read(node, key)) return -1;
        return switch (length.getValue()) {
            case 1 -> Byte.toUnsignedInt(buffer.getByte(0));
            case 4 -> buffer.getInt(0);
            default -> -1;
        };
    }

    static final class Group {
        final String id;
        final Set<String> classes = new HashSet<>();
        String name = "";
        String model = "—", reason = "";
        boolean connected;
        boolean classicConnected, leConnected;
        Integer handsFreeBattery, classicBattery, leBattery;
        int bluetoothClass;
        Integer battery;
        Double vendorHours;
        EarLevels ears;
        boolean charging, waiting;
        long readAt;

        Group(String id) { this.id = id; }

        Device device() {
            boolean bt = id.startsWith("BT:");
            if (bt && !connected) return null;
            // 蓝牙设备类别的第 8～12 位为主类别。电脑（含平板）和电话也会注册音频接口。
            int major = (bluetoothClass >> 8) & 31;
            if (bt && (major == 1 || major == 2)) return null;
            if (bt) {
                // 同一地址的经典蓝牙和 BLE 可同时留在设备树。免提服务自身的连接位可能为 0，
                // 应以所属传输的设备本体为准，遍历完成后再仲裁，避免离线缓存覆盖在线值。
                battery = classicConnected ? handsFreeBattery : null;
                if (battery == null && classicConnected) battery = classicBattery;
                if (battery == null && leConnected) battery = leBattery;
                if (battery == null) readAt = 0;
            }
            // 接收器自身也会注册键鼠接口。没有下游应答时不能再走通用 HID 分类。
            if (id.contains(ROG) || id.contains(LOGI)) {
                if (battery == null && !connected && !waiting) return null;
                reason = waiting ? "接收器保留上次响应" : "接收器下游应答";
                String type = id.contains(ROG) ? "键盘" : "鼠标";
                Device receiver = new Device(id, name, type, "2.4G 接收器", battery, charging, readAt, waiting);
                return vendorHours == null ? receiver : receiver.withHours(vendorHours, "G HUB 功耗模型（按关闭灯光估算）");
            }
            // Falchion 的宏功能还枚举出 Mouse，G502 也有键盘接口，型号优先于子接口。
            if (id.contains(FALCHION_USB) || isFalchion(name)) {
                reason = "Falchion 型号匹配";
                return new Device(id, name, "键盘", bt ? "蓝牙" : "USB", battery, charging, readAt, waiting);
            }
            if (id.contains(G502_USB) || isG502(name)) {
                reason = "G502 型号匹配";
                return new Device(id, name, "鼠标", bt ? "蓝牙" : "USB", battery, charging, readAt, waiting);
            }
            String lower = name.toLowerCase(Locale.ROOT);
            boolean receiver = lower.matches(".*(receiver|dongle|接收器|2\\.4g|lightspeed).*")
                    || id.contains(RedmiDongleBattery.MODEL);
            int input = (bluetoothClass >> 6) & 3;
            String kind;
            // 耳机的音量键、鼠标的宏键也会注册为键盘，不能逐个接口生成卡片。
            if (bt && major == 5 && input != 0) {
                // 外设次类别 bit 6 表示键盘，bit 7 表示指针，组合设备沿用键盘图标。
                kind = input == 2 ? "鼠标" : "键盘";
                reason = "蓝牙" + kind + "类";
            } else if (classes.contains("media") || major == 4 || lower.matches(".*(耳机|headset|headphone|buds|airpods).*")) {
                reason = classes.contains("media") ? "Media 接口" : major == 4 ? "蓝牙音频类" : "耳机名称";
                kind = "耳机";
            } else if (lower.contains("omni receiver")) {
                reason = "OMNI 名称";
                kind = "键鼠";
            } else if (lower.contains("keyboard") || lower.contains("键盘")) {
                reason = "键盘名称";
                kind = "键盘";
            } else if (classes.contains("mouse") || lower.contains("mouse")) {
                reason = classes.contains("mouse") ? "Mouse 接口" : "鼠标名称";
                kind = "鼠标";
            } else if (classes.contains("keyboard")) {
                reason = "Keyboard 接口";
                kind = "键盘";
            } else return null;
            if (id.contains(RedmiDongleBattery.MODEL)) {
                reason = "Redmi 闪联器型号";
                Device dongle = new Device(id, name, "耳机", "闪联器", battery, charging, readAt, waiting);
                return ears == null ? dongle : dongle.withLevels(ears, readAt);
            }
            String link = bt ? "蓝牙" : id.startsWith("ACPI") ? "内置" : receiver ? "2.4G 接收器" : "USB";
            return new Device(id, name.isBlank() ? link + " " + kind : name, kind, link, battery, charging, readAt, waiting);
        }
    }
}




