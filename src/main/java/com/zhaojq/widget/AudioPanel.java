package com.zhaojq.widget;

import javafx.animation.*;
import javafx.geometry.*;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.util.Duration;
import java.util.List;
import java.util.concurrent.*;
import javafx.application.Platform;

/** 两个独立通道共享同一套交互规则，设备选择与系统默认输出相互独立。 */
final class AudioPanel extends VBox {
    private final SonarMixer mixer;
    private final Settings settings;
    private final Runnable save;
    final Label summary = new Label("—");
    final Label destination = new Label("连接 Sonar…");
    private final Label notice = new Label();
    private final ExecutorService routes = Executors.newSingleThreadExecutor(r -> new Thread(r, "sonar-route"));
    private boolean switching, checking;
    private SonarRoute service;
    private int cycles;
    private long generation;
    private final Timeline timer;
    private final Channel output = new Channel(0);
    private final Channel input = new Channel(1);

    AudioPanel(Settings settings, Runnable save) {
        mixer = new SonarMixer(state -> {
            if (state == null || input.choices.getValue() == null) {
                input.enable(false);
                input.value.unavailable("—");
            } else input.display(state);
        });
        this.settings = settings;
        this.save = save;
        notice.setVisible(false);
        notice.managedProperty().bind(notice.visibleProperty());
        getChildren().addAll(notice, output, input, mixer);
        mixer.setVisible(false);
        mixer.setManaged(false);
        setSpacing(10);
        setPadding(new Insets(8));
        timer = new Timeline(new KeyFrame(Duration.seconds(1), e -> refresh()));
        timer.setCycleCount(Animation.INDEFINITE);
        timer.play();
    }

    void toggle(boolean open) {
        output.peak.running(open);
        input.peak.running(open);
        mixer.running(open && settings.showMixer);
        setManaged(open);
        setVisible(open);
        if (open) {
            refresh();
            timer.play();
        }
    }

    void showMixer(boolean show) {
        settings.showMixer = show;
        mixer.running(show && isVisible());
        mixer.setVisible(show && isVisible());
        mixer.setManaged(show && isVisible());
        if (isVisible()) refresh();
        save.run();
    }

    void refresh() {
        if (!switching && !checking) route(null, null);
        if (!isVisible()) return;
        try (Audio audio = new Audio()) {
            mixer.setDisable(false);
            mixer.reload(audio, settings.showMixer ? audio.list(0) : List.of(), audio.list(1), settings.showMixer);
        } catch (RuntimeException error) {
            mixer.setDisable(true);
            System.err.println(error);
        }
    }

    // GG 请求串行执行。用户操作会使旧快照失效，两个方向分别检查音量写入版本。
    private void route(Channel changed, String target) {
        long ticket = ++generation;
        long playbackVersion = output.writer.revision();
        long inputVersion = input.writer.revision();
        long micVersion = mixer.micVersion();
        boolean expanded = isVisible();
        checking = true;
        if (changed != null) {
            switching = true;
            output.choices.setDisable(true);
            input.choices.setDisable(true);
            changed.enable(false);
            changed.value.unavailable("…");
            if (changed == output) destination.setText("正在切换…");
        }
        routes.execute(() -> {
            try {
                if (changed != null || service == null || ++cycles % 30 == 0) service = new SonarRoute();
                SonarRoute.Snapshot data;
                if (changed == input) data = service.selectMic(target);
                else if (changed == output) data = service.select(target);
                else data = service.read();
                Audio.State mic = expanded ? readMic() : null;
                Platform.runLater(() -> {
                    if (ticket != generation || routes.isShutdown()) return;
                    checking = switching = false;
                    output.choices.setDisable(false);
                    input.choices.setDisable(false);
                    if (changed == input) settings.recording = data.micId();
                    if (changed == output) settings.playback = data.current();
                    if (changed != null) save.run();
                    if (changed != null || !notice.getText().startsWith("切换")) notice.setVisible(false);
                    try (Audio audio = new Audio()) {
                        output.reload(audio, data.targets(), data.current(), playbackVersion);
                        input.reload(audio, data.inputs(), data.micId(), inputVersion);
                        if (expanded && !input.value.isFocused() && !input.volume.isPressed() && !input.volume.isValueChanging())
                            mixer.updateMic(service, mic, micVersion);
                    } catch (RuntimeException error) {
                        notice.setText(error.getMessage());
                        notice.setVisible(true);
                    }
                });
            } catch (Exception error) {
                service = null;
                Platform.runLater(() -> {
                    if (ticket != generation || routes.isShutdown()) return;
                    checking = switching = false;
                    if (changed == null) {
                        output.disconnect();
                        input.disconnect();
                        mixer.updateMic(null, null, micVersion);
                        summary.setText("—");
                        destination.setText("Sonar 未就绪");
                    } else {
                        changed.disconnect();
                        refresh();
                    }
                    notice.setText((changed == null ? "" : "切换失败 · ") + error.getMessage());
                    notice.setVisible(true);
                });
            }
        });
    }

    private Audio.State readMic() {
        try { return service.microphone(null, null); }
        catch (Exception error) {
            System.err.println("Sonar 麦克风读取失败 " + error);
            return null;
        }
    }

    private String shortName(String name) {
        if (name.contains("Redmi Buds Flash Dongle")) return "Redmi Buds 6 电竞版";
        if (name.contains("Realtek")) return "Realtek 扬声器";
        return name.split(" \\(")[0];
    }

    Menu gainMenu() {
        Menu menu = new Menu("高级 · 输入增益");
        Label caption = new Label();
        Slider gain = new Slider(0, 100, 0);
        var device = input.choices.getValue();
        menu.setDisable(device == null || switching);
        if (menu.isDisable()) return menu;
        VolumeWriter hardware = new VolumeWriter(() -> device,
                state -> caption.setText("物理麦克风  " + state.percent() + "%"),
                error -> caption.setText("增益写入失败"));
        menu.setOnShowing(e -> {
            gain.setOnMouseReleased(null);
            try (Audio audio = new Audio()) {
                int level = audio.access(device, null, null).percent();
                gain.setValue(level);
                caption.setText("物理麦克风  " + level + "%");
                gain.setDisable(false);
                gain.setOnMouseReleased(event -> hardware.send((int) Math.round(gain.getValue()), null));
            } catch (RuntimeException error) {
                caption.setText("设备已断开");
                gain.setDisable(true);
            }
        });
        gain.valueProperty().addListener((o, old, value) -> caption.setText("物理麦克风  " + Math.round(value.doubleValue()) + "%"));
        menu.getItems().add(new CustomMenuItem(new VBox(7, new Label(device.name()), caption, gain), false));
        return menu;
    }

    void pause() { timer.stop(); }

    void resume() { timer.play(); refresh(); }

    void shutdown() {
        timer.stop();
        toggle(false);
        routes.shutdown();
        VolumeWriter.shutdown();
    }
    private final class Channel extends VBox {
        final int flow;
        final ComboBox<Audio.Endpoint> choices = new ComboBox<>();
        final Slider volume = new Slider(0, 100, 0);
        final PercentField value = new PercentField(n -> apply(n, null));
        final PeakBar peak = new PeakBar(volume, () -> volume.isDisabled() ? null : choices.getValue());
        final Button mute = new Button("静音");
        final VolumeWriter writer = new VolumeWriter(choices::getValue, this::display, this::fail);
        boolean loading;
        boolean muted;

        Channel(int flow) {
            this.flow = flow;
            choices.setPromptText(flow == 0 ? "选择播放设备" : "选择录音设备");
            choices.setPrefWidth(310);
            choices.setMinWidth(0);
            HBox.setHgrow(choices, Priority.ALWAYS);
            HBox title = new HBox(10, Cards.label(flow == 0 ? "播放" : "输入", 13, "white"), choices);
            title.setAlignment(Pos.CENTER_LEFT);
            volume.setBlockIncrement(2);
            HBox.setHgrow(peak, Priority.ALWAYS);
            mute.setMinWidth(78);
            HBox controls = new HBox(10, peak, value, mute);
            controls.setAlignment(Pos.CENTER_LEFT);
            getChildren().addAll(title, controls);
            setSpacing(6);
            choices.setOnAction(e -> {
                if (loading || choices.getValue() == null) return;
                route(this, choices.getValue().id());
            });
            // setValue 回填也会触发监听器，loading 防止读取动作意外变成系统音量写入。
            volume.valueProperty().addListener((obs, before, after) -> {
                if (loading) return;
                value.show((int) Math.round(after.doubleValue()));
                if (flow == 0 && !muted) summary.setText(Math.round(after.doubleValue()) + "%");
                apply((int) Math.round(after.doubleValue()), null);
            });
            volume.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_RELEASED, e -> {
                if (e.getButton() == javafx.scene.input.MouseButton.PRIMARY) apply((int) Math.round(volume.getValue()), null);
            });
            mute.setOnAction(e -> apply(null, !muted));
            enable(false);
        }

        void disconnect() {
            loading = true;
            choices.setValue(null);
            choices.setDisable(true);
            enable(false);
            value.unavailable("—");
            loading = false;
        }

        void reload(Audio audio, List<Audio.Endpoint> items, String id, long revision) {
            if (revision != writer.revision() || writer.busy() || value.isFocused() || choices.isShowing() || volume.isPressed() || volume.isValueChanging()) return;
            loading = true;
            try {

                choices.setPromptText(flow == 0 ? "多路输出，选择后统一切换" : "选择麦克风");
                if (!items.equals(choices.getItems())) choices.getItems().setAll(items);
                var selected = items.stream().filter(ep -> ep.id().equals(id)).findFirst().orElse(null);
                choices.setValue(selected);
                choices.setTooltip(selected == null ? null : new Tooltip(selected.name()));
                if (flow == 0) {
                    destination.setText(selected == null ? "多路输出" : shortName(selected.name()));
                    destination.setTooltip(choices.getTooltip());
                    if (selected == null) summary.setText("—");
                }
                if (selected == null) {
                    enable(false);
                    value.unavailable(id == null ? "—" : "已断开");
                } else if (flow == 0) display(audio.access(selected, null, null));
            } catch (RuntimeException error) {
                fail(error);
            } finally { loading = false; }
        }

        void apply(Integer percent, Boolean muteState) {
            if (loading || choices.getValue() == null) return;
            if (flow == 1) mixer.setMic(percent, muteState);
            else writer.send(percent, muteState);
        }

        void display(Audio.State state) {
            boolean old = loading;
            loading = true;
            enable(true);
            if (!volume.isPressed() && !volume.isValueChanging()) {
                volume.setValue(state.percent());
                value.show(state.percent());
            }
            if (flow == 0) summary.setText(state.muted() ? "静音" : state.percent() + "%");
            muted = state.muted();
            mute.setText(muted ? "取消静音" : "静音");
            mute.setStyle(muted ? "-fx-background-color:#a5495dcc;" : "");
            loading = old;
        }

        void enable(boolean active) {
            volume.setDisable(!active);
            mute.setDisable(!active);
        }

        void fail(RuntimeException cause) {
            enable(false);
            value.unavailable("不可用");
            value.setTooltip(new Tooltip(cause.getMessage()));
            System.err.println(cause.getMessage());
        }
    }
}







