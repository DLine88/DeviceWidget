package com.zhaojq.widget;

import com.sun.jna.*;
import com.sun.jna.platform.win32.Guid.GUID;
import com.sun.jna.ptr.*;
import com.sun.jna.win32.StdCallLibrary;
import java.util.*;

/** Windows Core Audio。每次操作在同一线程初始化 COM、访问指定端点、逆序释放接口。 */
final class Audio implements AutoCloseable {
    record Endpoint(String id, String name) {
        @Override public String toString() { return name; }
    }
    record State(int percent, boolean muted) {}

    private interface Ole extends StdCallLibrary {
        Ole API = Native.load("ole32", Ole.class);
        int CoInitializeEx(Pointer reserved, int mode);
        int CoCreateInstance(GUID cls, Pointer outer, int context, GUID iid, PointerByReference out);
        void CoUninitialize();
        void CoTaskMemFree(Pointer data);
        int PropVariantClear(Pointer value);
    }

    /** COM 接口地址指向虚函数表。前三项固定为 QueryInterface、AddRef、Release。 */
    private record Com(Pointer address) implements AutoCloseable {
        void call(int slot, Object... args) {
            Pointer method = address.getPointer(0).getPointer((long) slot * Native.POINTER_SIZE);
            Object[] params = new Object[args.length + 1];
            params[0] = address; // 原生实例方法显式传入 this
            System.arraycopy(args, 0, params, 1, args.length);
            int result = Function.getFunction(method, Function.ALT_CONVENTION).invokeInt(params);
            if (slot != 2) check(result, "COM 方法 " + slot);
        }
        Com obtain(int slot, Object... args) {
            PointerByReference out = new PointerByReference();
            Object[] params = Arrays.copyOf(args, args.length + 1);
            params[args.length] = out;
            call(slot, params);
            return new Com(out.getValue());
        }
        public void close() { call(2); }
    }

    private final Com enumerator;
    private static final Memory LABEL = ConfigManager.key("a45c254e-df1c-4efd-8020-67d146a850e0", 14);

    Audio() {
        check(Ole.API.CoInitializeEx(null, 2), "初始化音频线程");
        try {
            PointerByReference out = new PointerByReference();
            check(Ole.API.CoCreateInstance(new GUID("bcde0395-e52f-467c-8e3d-c4579291692e"), null, 1,
                    new GUID("a95664d2-9614-4f35-a746-de8db63617e6"), out), "创建音频枚举器");
            enumerator = new Com(out.getValue());
        } catch (RuntimeException error) {
            Ole.API.CoUninitialize();
            throw error;
        }
    }

    List<Endpoint> list(int flow) {
        List<Endpoint> endpoints = new ArrayList<>();
        // 0 表示播放，1 表示录音。只请求 DEVICE_STATE_ACTIVE，过滤已拔出或禁用的端点。
        try (Com collection = enumerator.obtain(3, flow, 1)) {
            IntByReference count = new IntByReference();
            collection.call(3, count);
            for (int i = 0; i < count.getValue(); i++) {
                try (Com device = collection.obtain(4, i); Com store = device.obtain(4, 0);
                     Memory value = new Memory(24)) {
                    value.clear();
                    PointerByReference id = new PointerByReference();
                    device.call(5, id);
                    try {
                        store.call(5, LABEL, value);
                        String key = id.getValue().getWideString(0);
                        // PROPVARIANT 的 vt=31 表示宽字符串，联合体从第 8 字节开始。
                        String name = value.getShort(0) == 31 ? value.getPointer(8).getWideString(0) : key;
                        endpoints.add(new Endpoint(key, name));
                    } finally {
                        Ole.API.PropVariantClear(value);
                        Ole.API.CoTaskMemFree(id.getValue());
                    }
                }
            }
        }
        return endpoints;
    }

    /** null 参数只读。写入后回读驱动实际值，避免把设备的离散音量档位显示为请求值。 */
    private final Map<String, Com> volumeControls = new HashMap<>();

    State access(Endpoint endpoint, Integer percent, Boolean mute) {
        GUID volumeId = new GUID("5cdf2c82-841e-4546-9722-0cf74078229a");
        Com volume = volumeControls.computeIfAbsent(endpoint.id(), id -> {
            try (Com device = enumerator.obtain(5, new WString(id))) {
                return device.obtain(3, volumeId, 23, null);
            }
        });
        try {
            if (percent != null) volume.call(7, Math.max(0, Math.min(100, percent)) / 100f, null);
            if (mute != null) volume.call(14, mute ? 1 : 0, null);
            FloatByReference level = new FloatByReference();
            IntByReference muted = new IntByReference();
            volume.call(9, level);
            volume.call(15, muted);
            return new State(Math.round(level.getValue() * 100), muted.getValue() != 0);
        } catch (RuntimeException error) {
            volumeControls.remove(endpoint.id()).close();
            throw error;
        }
    }

    // 每个端点只激活一次电平接口。只取瞬时幅度，不打开录音流。
    private final Map<String, Com> meters = new HashMap<>();
    private final FloatByReference amplitude = new FloatByReference();

    float peak(Endpoint endpoint) {
        Com meter = meters.computeIfAbsent(endpoint.id(), id -> {
            try (Com device = enumerator.obtain(5, new WString(id))) {
                return device.obtain(3, new GUID("c02216f6-8c67-4b5b-9d00-d008e73e0064"), 23, null);
            }
        });
        meter.call(3, amplitude);
        return amplitude.getValue();
    }
    private static void check(int result, String action) {
        if (result < 0) throw new IllegalStateException(action + "失败，HRESULT=" + Integer.toHexString(result));
    }
    public void close() {
        volumeControls.values().forEach(Com::close);
        meters.values().forEach(Com::close);
        enumerator.close();
        Ole.API.CoUninitialize();
    }
}



