package com.zhaojq.widget;

import com.sun.jna.Memory;
import com.sun.jna.ptr.PointerByReference;
import javafx.application.Platform;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.Consumer;
import static com.zhaojq.widget.ConfigManager.*;

/** 系统回调只提交任务，昂贵的设备属性查询放在单线程队列里，最后回到 JavaFX 线程。 */
final class Monitor implements AutoCloseable {
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "device-scan");
        thread.setDaemon(true);
        return thread;
    });
    private final BudsReader buds = new BudsReader(this::budsChanged);
    private final DeviceLog log = new DeviceLog(Settings.DIR);
    private final RuntimeEstimate estimate = new RuntimeEstimate(Settings.DIR);
    private final Scanner scanner = new Scanner();
    private final Consumer<List<Device>> onResult;
    private final Consumer<String> onError;
    private final PointerByReference handle = new PointerByReference();
    // 原生代码只保留函数指针，Java 字段必须持有 listener，避免回调被 GC 回收。
    private final Listener listener = (contextHandle, context, action, data, size) -> {
        request(150);
        return 0;
    };
    private ScheduledFuture<?> pending;
    private boolean registered;

    Monitor(Consumer<List<Device>> onResult, Consumer<String> onError) {
        this.onResult = onResult;
        this.onError = onError;
    }

    void start() {
        // CM_NOTIFY_FILTER 的联合体最大成员为 WCHAR[200]，前四个 DWORD 共 16 字节。
        try (Memory filter = new Memory(416)) {
            filter.clear();
            filter.setInt(0, 416);
            filter.setInt(4, 1); // ALL_INTERFACE_CLASSES
            int result = API.CM_Register_Notification(filter, null, listener, handle);
            registered = result == 0;
            if (!registered) System.err.println("设备监听降级为轮询，CONFIGRET=" + result);
        }
        // 关闭无线外设时接收器仍插着，Windows 可能没有接口变更事件，定时重查槽位。
        worker.execute(this::poll);
    }

    private void poll() {
        long start = System.nanoTime();
        refresh(false, !registered);
        // 从本轮开始计时，扣除采集耗时。慢设备超时时跳过错过的时刻，避免积压补采。
        long remaining = TimeUnit.SECONDS.toNanos(1) - (System.nanoTime() - start);
        synchronized (this) {
            if (!worker.isShutdown()) worker.schedule(this::poll, Math.max(0, remaining), TimeUnit.NANOSECONDS);
        }
    }

    private synchronized void budsChanged() {
        if (!worker.isShutdown()) worker.schedule(() -> refresh(true, false), 100, TimeUnit.MILLISECONDS);
    }

    synchronized void request(long delayMillis) {
        if (worker.isShutdown()) return;
        if (pending != null) {
            if (delayMillis > 0) return;
            pending.cancel(false);
        }
        pending = worker.schedule(() -> {
            // 扫描过程中到达的后续插拔事件仍需排队，避免漏掉接口的最终状态。
            synchronized (this) { pending = null; }
            refresh(false, true);
        }, delayMillis, TimeUnit.MILLISECONDS);
    }

    private void refresh(boolean earsOnly, boolean discover) {
        try {
            List<Device> found = earsOnly ? scanner.snapshot() : scanner.scan(discover, true);
            var devices = estimate.update(buds.enrich(found), System.currentTimeMillis());
            scanner.logDevices(log, devices);
            Platform.runLater(() -> onResult.accept(devices));
        } catch (RuntimeException error) {
            error.printStackTrace();
            Platform.runLater(() -> onError.accept("读取失败，右键重试"));
        }
    }

    public void close() {
        if (registered) API.CM_Unregister_Notification(handle.getValue());
        synchronized (this) { worker.shutdownNow(); }
        scanner.close();
        buds.close();
    }
}
