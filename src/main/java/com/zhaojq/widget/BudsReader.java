package com.zhaojq.widget;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** 专用蓝牙通道由独立进程维护，普通键鼠扫描线程不会等待耳机连接或读取。 */
final class BudsReader implements AutoCloseable {
    private final Runnable changed;

    BudsReader(Runnable changed) {
        this.changed = changed;
    }

    private Process process;
    private String selected;
    private long retryAt, received;
    private EarLevels levels;
    private boolean closed;

    synchronized List<Device> enrich(List<Device> devices) {
        if (closed) return devices;
        var matches = devices.stream().filter(d -> d.id().matches("BT:[0-9A-F]{12}")
                && d.name().toUpperCase(Locale.ROOT).contains("REDMI BUDS 6 PRO")).toList();
        String id = matches.size() == 1 ? matches.get(0).id() : null;
        if (!Objects.equals(selected, id)) {
            stop();
            selected = id;
            retryAt = 0;
        }
        if (id == null) return devices;
        long now = System.currentTimeMillis();
        if (process != null && (!process.isAlive() || now - received > 35000)) stop();
        if (process == null && now >= retryAt) {
            retryAt = now + 30000;
            try {
                Path jar = Path.of(BudsReader.class.getProtectionDomain().getCodeSource().getLocation().toURI());
                Path dir = Files.isDirectory(jar) ? jar.resolveSibling("bundle") : jar.getParent();
                Path reader = dir.resolve("buds/BudsReader.dll");
                Path dotnet = Path.of(System.getenv("ProgramFiles"), "dotnet", "dotnet.exe");
                if (!Files.isRegularFile(reader) || !Files.isRegularFile(dotnet)) return devices;
                Process child = new ProcessBuilder(dotnet.toString(), reader.toString(), id.substring(3))
                        .redirectError(ProcessBuilder.Redirect.INHERIT).start();
                process = child;
                received = now;
                Thread listener = new Thread(() -> listen(child), "buds-levels");
                listener.setDaemon(true);
                listener.start();
            } catch (IOException | java.net.URISyntaxException error) {
                System.err.println("蓝牙耳机分耳读取不可用 " + error);
            }
        }
        if (levels == null) return devices;
        return devices.stream().map(d -> d.id().equals(id) ? d.withLevels(levels, received) : d).toList();
    }

    private void listen(Process child) {
        try (var input = child.inputReader()) {
            String line;
            while ((line = input.readLine()) != null) {
                int[] raw = Arrays.stream(line.split(" ")).mapToInt(Integer::parseInt).toArray();
                if (raw.length != 3 || Arrays.stream(raw).anyMatch(v -> v != -1 && (v < 0 || v > 228 || (v & 127) > 100))) continue;
                synchronized (this) {
                    if (process != child) return;
                    received = System.currentTimeMillis();
                    // 充电仓合盖后可能停止上报，只在本次连接内保留带时间的仓电量。
                    EarLevels next = new EarLevels(raw[0], raw[1], raw[2], raw[2] < 0 ? 0 : received)
                            .withCachedCase(levels);
                    boolean same = levels != null && levels.left() == next.left() && levels.right() == next.right()
                            && levels.box() == next.box();
                    levels = next;
                    if (same) continue;
                }
                // 在锁外通知扫描线程，避免关机时与监听器互相等待。
                changed.run();
            }
        } catch (IOException | NumberFormatException error) {
            if (child.isAlive()) System.err.println("分耳数据读取异常 " + error);
        }
    }

    private void stop() {
        levels = null;
        if (process == null) return;
        Process previous = process;
        process = null;
        try {
            previous.getOutputStream().close();
            if (!previous.waitFor(250, TimeUnit.MILLISECONDS)) previous.destroy();
        } catch (IOException error) {
            previous.destroy();
            System.err.println("关闭耳机读取进程失败 " + error);
        } catch (InterruptedException interrupted) {
            previous.destroy();
            Thread.currentThread().interrupt();
        }
    }

    public synchronized void close() {
        closed = true;
        stop();
    }
}
