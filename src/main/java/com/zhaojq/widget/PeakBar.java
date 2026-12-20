package com.zhaojq.widget;

import javafx.animation.*;
import javafx.geometry.*;
import javafx.scene.control.Slider;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.scene.shape.Rectangle;
import javafx.util.Duration;
import java.util.function.Supplier;

/** 独立的窄条只负责画电平。用户设定值仍由 Slider 控制。 */
final class PeakBar extends StackPane {
    private final Rectangle bar = new Rectangle(0, 0, Color.web("#21d8a2"));
    private final Supplier<Audio.Endpoint> selected;
    private final boolean vertical;
    private final Timeline timer;
    private Audio session;
    private Audio.Endpoint active;
    private double level;
    private long retryAt;

    PeakBar(Slider slider, Supplier<Audio.Endpoint> selected) {
        this.selected = selected;
        vertical = slider.getOrientation() == Orientation.VERTICAL;
        bar.setMouseTransparent(true);
        bar.setArcWidth(4);
        bar.setArcHeight(4);
        bar.setManaged(false);
        getChildren().addAll(slider, bar);
        slider.valueProperty().addListener((o, old, value) -> fillTrack(slider));
        slider.skinProperty().addListener((o, old, skin) -> fillTrack(slider));
        timer = new Timeline(new KeyFrame(Duration.millis(60), e -> tick()));
        timer.setCycleCount(Animation.INDEFINITE);
    }

    private void fillTrack(Slider slider) {
        var track = slider.lookup(".track");
        if (track == null) return;
        int percent = (int) Math.round(slider.getValue());
        String direction = vertical ? "top" : "right";
        track.setStyle("-fx-background-color:linear-gradient(to " + direction
                + ", #ffffffbf " + percent + "%, #e8f4ff42 " + percent + "%);");
    }

    void running(boolean on) {
        if (on) timer.play();
        else { timer.stop(); reset(); }
    }

    private void reset() {
        if (session != null) session.close();
        session = null;
        active = null;
        level = 0;
        bar.setVisible(false);
    }

    private void tick() {
        var endpoint = selected.get();
        if (active != null && !active.equals(endpoint)) reset();
        if (endpoint == null || System.nanoTime() < retryAt) return;
        try {
            if (session == null) {
                session = new Audio();
                active = endpoint;
            }
            // 峰值快速抬升、缓慢回落。开方让较弱的声音在短轨道上也可见。
            double peak = Math.sqrt(Math.min(1, Math.max(0, session.peak(endpoint))));
            level = Math.max(peak, level * .78);
            bar.setVisible(level > .005);
            double length = Math.max(0, (vertical ? getHeight() : getWidth()) - 14) * level;
            bar.setWidth(vertical ? 4 : length);
            bar.setHeight(vertical ? length : 3);
            bar.relocate(vertical ? getWidth() / 2 + 8 : 7, vertical ? getHeight() - 7 - length : getHeight() - 3);
        } catch (RuntimeException error) {
            System.err.println(endpoint.name() + " 电平不可用 " + error.getMessage());
            reset();
            retryAt = System.nanoTime() + 5_000_000_000L;
        }
    }
}
