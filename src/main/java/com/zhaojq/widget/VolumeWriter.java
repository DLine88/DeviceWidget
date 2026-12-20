package com.zhaojq.widget;

import javafx.application.Platform;
import java.util.concurrent.*;
import java.util.function.*;

/** 所有拖动共用一个 COM 线程。相邻音量写入只保留最新值，静音与音量分别合并。 */
final class VolumeWriter {
    private static final ScheduledExecutorService queue = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "volume-control");
        t.setDaemon(true);
        return t;
    });
    private static Audio audio;
    private final Supplier<Audio.Endpoint> selected;
    private final Consumer<Audio.State> display;
    private final Consumer<RuntimeException> failure;
    SonarRoute sonar;
    private volatile long version;
    private boolean busy;
    private Pending pending;
    private static final class Pending {
        Audio.Endpoint endpoint;
        SonarRoute sonar;
        Integer percent;
        Boolean muted;
        long sequence;
    }

    VolumeWriter(Supplier<Audio.Endpoint> selected, Consumer<Audio.State> display, Consumer<RuntimeException> failure) {
        this.selected = selected;
        this.display = display;
        this.failure = failure;
    }

    boolean busy() { return busy; }
    long revision() { return version; }

    synchronized void send(Integer percent, Boolean muted) {
        Audio.Endpoint endpoint = selected.get();
        if (endpoint == null) return;
        if (pending == null || !pending.endpoint.equals(endpoint)) {
            Pending next = new Pending();
            next.endpoint = endpoint;
            next.sonar = sonar;
            pending = next;
            queue.schedule(() -> flush(next), 12, TimeUnit.MILLISECONDS);
        }
        busy = true;
        if (percent != null) pending.percent = percent;
        if (muted != null) pending.muted = muted;
        pending.sequence = ++version;
    }

    private void flush(Pending job) {
        synchronized (this) { if (pending == job) pending = null; }
        try {
            Audio.State state;
            if (job.sonar != null) {
                state = job.sonar.microphone(job.percent, job.muted);
            } else {
                if (audio == null) audio = new Audio();
                state = audio.access(job.endpoint, job.percent, job.muted);
            }
            Platform.runLater(() -> finish(job, () -> display.accept(state)));
        } catch (java.io.IOException error) {
            Platform.runLater(() -> finish(job, () -> failure.accept(new IllegalStateException("GG 麦克风写入失败", error))));
        } catch (RuntimeException error) {
            Platform.runLater(() -> finish(job, () -> failure.accept(error)));
        }
    }

    private void finish(Pending job, Runnable action) {
        if (version != job.sequence) return;
        busy = false;
        if (job.endpoint.equals(selected.get())) action.run();
    }

    static void shutdown() {
        queue.schedule(() -> { if (audio != null) audio.close(); }, 20, TimeUnit.MILLISECONDS);
        queue.shutdown();
        try { queue.awaitTermination(1, TimeUnit.SECONDS); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    }
}

