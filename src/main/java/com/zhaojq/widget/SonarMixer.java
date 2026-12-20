package com.zhaojq.widget;

import javafx.geometry.*;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import java.util.*;
import java.util.function.Consumer;

/** Sonar 将不同混音通道暴露为独立的 Windows 端点。按方向和名称发现，写入时只用 ID。 */
final class SonarMixer extends HBox {
    private final Strip microphone = new Strip("Microphone", "麦克风", "#ffbc61", 1);
    private final List<Strip> strips = List.of(
            new Strip("Gaming", "游戏", "#39dfbd", 0),
            new Strip("Chat", "聊天", "#58c7ff", 0),
            new Strip("Media", "媒体", "#ff76b3", 0),
            new Strip("Aux", "辅助", "#b59aff", 0),
            microphone);

    // 两处麦克风控件共用一个写入队列和版本号，避免相互回写。
    SonarMixer(Consumer<Audio.State> mirror) {
        microphone.mirror = mirror;
        setSpacing(5);
        setAlignment(Pos.CENTER);
        getChildren().addAll(strips);
    }

    void setMic(Integer percent, Boolean muted) {
        microphone.write(percent, muted);
    }

    long micVersion() { return microphone.writer.revision(); }

    void updateMic(SonarRoute service, Audio.State state, long revision) {
        if (microphone.writer.busy() || revision != micVersion() || microphone.level.isFocused()) return;
        microphone.writer.sonar = service;
        if (state == null || microphone.endpoint == null) {
            microphone.setDisable(true);
            microphone.level.unavailable("—");
            microphone.mirror.accept(null);
        } else microphone.display(state);
    }

    void running(boolean on) {
        strips.forEach(strip -> strip.peak.running(on));
    }

    void reload(Audio audio, List<Audio.Endpoint> outputs, List<Audio.Endpoint> inputs, boolean show) {
        boolean found = false;
        // 隐藏面板后只维护麦克风绑定，停止其余四路的枚举和电平采样。
        for (Strip strip : strips) {
            if (!show && strip.flow == 0) continue;
            List<Audio.Endpoint> source = strip.flow == 0 ? outputs : inputs;
            strip.bind(audio, source);
            found |= strip.endpoint != null;
        }
        setManaged(show && found);
        setVisible(show && found);
    }

    private static final class Strip extends VBox {
        final int flow;
        final String prefix;
        final Slider slider = new Slider(0, 100, 0);
        final PercentField level = new PercentField(n -> write(n, null));
        final PeakBar peak;
        final Button mute = new Button("静音");
        Audio.Endpoint endpoint;
        boolean muted, updating;
        Consumer<Audio.State> mirror;
        final VolumeWriter writer = new VolumeWriter(() -> endpoint, this::display, this::unavailable);

        Strip(String channel, String title, String color, int flow) {
            this.flow = flow;
            setDisable(true);
            prefix = "SteelSeries Sonar - " + channel;
            setAlignment(Pos.CENTER);
            setSpacing(6);
            setPrefWidth(71);
            setPadding(new Insets(9, 3, 8, 3));
            setStyle("-fx-accent:" + color + ";");
            slider.setOrientation(Orientation.VERTICAL);
            slider.setPrefHeight(96);
            peak = new PeakBar(slider, () -> isDisabled() ? null : endpoint);
            slider.setBlockIncrement(2);
            slider.valueProperty().addListener((o, old, current) -> {
                if (updating) return;
                level.show((int) Math.round(current.doubleValue()));
                write((int) Math.round(current.doubleValue()), null);
            });
            slider.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_RELEASED, e -> {
                if (e.getButton() == javafx.scene.input.MouseButton.PRIMARY) write((int) Math.round(slider.getValue()), null);
            });
            mute.setMinWidth(55);
            mute.setOnAction(e -> write(null, !muted));
            var heading = Cards.label(title, 12, color);
            var dot = new javafx.scene.shape.Circle(3, javafx.scene.paint.Color.web(color));
            heading.setGraphic(dot);
            getChildren().addAll(heading, peak, level, mute);
        }

        void bind(Audio audio, List<Audio.Endpoint> candidates) {
            if (writer.busy() || level.isFocused() || slider.isPressed() || slider.isValueChanging()) return;
            endpoint = candidates.stream().filter(ep -> ep.name().equals(prefix) || ep.name().startsWith(prefix + " ("))
                    .findFirst().orElse(null);
            if (endpoint == null) {
                setDisable(true);
                level.unavailable("—");
                return;
            }
            // 虚拟录音端点只提供实时电平，推子状态由 GG 回读。
            if (flow == 1) return;
            try { display(audio.access(endpoint, null, null)); }
            catch (RuntimeException error) { unavailable(error); }
        }

        void write(Integer percent, Boolean muteState) {
            if (endpoint == null || updating || isDisabled()) return;
            if (mirror != null) {
                if (writer.sonar == null) return;
                display(new Audio.State(percent == null ? (int) Math.round(slider.getValue()) : percent,
                        muteState == null ? muted : muteState));
            }
            writer.send(percent, muteState);
        }

        void display(Audio.State state) {
            updating = true;
            setDisable(false);
            if (!slider.isPressed() && !slider.isValueChanging()) {
                slider.setValue(state.percent());
                level.show(state.percent());
            }
            muted = state.muted();
            mute.setText(muted ? "恢复" : "静音");
            mute.setStyle(muted ? "-fx-background-color:#964057;" : "");
            updating = false;
            if (mirror != null) mirror.accept(state);
        }

        void unavailable(RuntimeException error) {
            setDisable(true);
            level.unavailable("断开");
            if (mirror != null) mirror.accept(null);
            System.err.println(prefix + " " + error.getMessage());
        }
    }
}




