package com.zhaojq.widget;

import javafx.application.*;
import javafx.geometry.*;
import javafx.scene.*;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.transform.Scale;
import javafx.stage.*;
import java.io.IOException;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.*;

public final class Widget extends Application {
    private final VBox panel = new VBox(4);
    private final Label status = Cards.label("正在扫描…", 12, "#b3c5da");
    private final List<Region> cards = new ArrayList<>();
    private Pane deviceLayout;
    private List<Device> devices = List.of();
    private Stage stage;
    private final DesktopShell shell = new DesktopShell();
    private final VBox floating = new VBox(4);
    private Stage mixerWindow;
    private ResizeGrip mainGrip, audioGrip;
    private boolean trayAvailable, reopenAudio;
    private Settings settings;
    private AudioPanel audio;
    private Monitor monitor;
    private FileChannel instance;
    private double offsetX, offsetY;
    private boolean moving, movingAudio, scanning = true;
    private ContextMenu menu;
    private final javafx.animation.Timeline layerCheck = new javafx.animation.Timeline(
            new javafx.animation.KeyFrame(javafx.util.Duration.seconds(1), e -> restoreDesktop()));

    @Override public void start(Stage window) throws IOException {
        stage = window;
        try { settings = Settings.load(); }
        catch (IOException error) {
            new Alert(Alert.AlertType.ERROR, error.getMessage()).showAndWait();
            Platform.exit();
            return;
        }
        instance = FileChannel.open(Settings.DIR.resolve("widget.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        if (instance.tryLock() == null) { Platform.exit(); return; }
        stage.initStyle(StageStyle.TRANSPARENT);
        stage.setTitle("DeviceWidget · 外设");
        layerCheck.setCycleCount(javafx.animation.Animation.INDEFINITE);
        watchLayer(stage);
        panel.setPadding(new Insets(16, 17, 16, 17));
        // Group 的布局边界包含子节点缩放后的范围，让窗口尺寸与实际可点击区域一致。
        Scene scene = transparentScene(panel);
        scene.getStylesheets().add(Objects.requireNonNull(getClass().getResource("/widget.css")).toExternalForm());
        stage.setScene(scene);
        mainGrip = new ResizeGrip(stage, panel, settings, false, () -> { dropped(false); fit(); save(); });
        audio = new AudioPanel(settings, this::save);
        audio.layoutBoundsProperty().addListener((o, before, after) -> {
            if (before.getHeight() != after.getHeight()) Platform.runLater(() -> { fit(); fitAudio(); });
        });
        audio.toggle(false);
        stage.getIcons().add(new javafx.scene.image.Image("/icon128.png"));
        trayAvailable = shell.install(this::toggleWidget, () -> { reveal(); openAudio(true); }, this::home);
        if (trayAvailable) {
            Platform.setImplicitExit(false);
            stage.setOnCloseRequest(e -> { e.consume(); toggleWidget(); });
        }
        scene.setOnContextMenuRequested(e -> showMenu(e.getScreenX(), e.getScreenY()));
        scene.setOnScroll(e -> {
            if (e.isControlDown() && e.getDeltaY() != 0) zoom(e.getDeltaY() > 0 ? 10 : -10);
        });
        render();
        stage.show();
        applyLayer();
        Screen.getScreens().addListener((javafx.collections.ListChangeListener<Screen>) change ->
                Platform.runLater(() -> { fit(); fitAudio(); }));
        fit();
        monitor = new Monitor(found -> {
            // 两台同型号设备同时出现时仍按各自接口区分，避免共享拖拽目标。
            List<Device> next = found.stream().map(d -> {
                long sameModel = found.stream().filter(other -> d.name().equalsIgnoreCase(other.name())).count();
                return sameModel == 1 ? settings.preferences(d) : d;
            }).toList();
            if (!scanning && status.getText().isEmpty() && refreshCards(next)) {
                devices = next;
                return;
            }
            scanning = false;
            devices = next;
            status.setText("");
            render();
        }, message -> { status.setText(message); render(); });
        monitor.start();
        audio.refresh();
        if (getParameters().getRaw().contains("--audio-panel")) openAudio(true);
    }

    private Scene transparentScene(VBox surface) {
        // 阴影和子节点也必须裁在圆角内，宽高随展开、收起和缩放同步变化。
        var clip = new javafx.scene.shape.Rectangle();
        clip.widthProperty().bind(surface.widthProperty());
        clip.heightProperty().bind(surface.heightProperty());
        clip.setArcWidth(42);
        clip.setArcHeight(42);
        surface.setClip(clip);
        Group root = new Group(surface);
        root.setStyle("-fx-background-color:transparent;");
        return new Scene(root, Color.TRANSPARENT);
    }

    private void glass() {
        boolean light = DesktopShell.light(settings.theme);
        String tint = light ? "245,244,241" : "烟灰".equals(settings.theme) ? "58,55,56" : "15,20,29";
        for (VBox surface : List.of(panel, floating)) {
            surface.getStyleClass().setAll("glass", light ? "light" : "dark");
            if (settings.opacity == 0) {
                surface.setStyle("-fx-background-color:transparent;-fx-border-color:transparent;");
            } else {
                surface.setStyle("-fx-background-color:rgba(" + tint + "," + settings.opacity / 100.0 + ");");
            }
        }
    }

    private boolean desktopLayer() { return "桌面层".equals(settings.layer); }

    private void restoreDesktop() {
        if (desktopLayer() && stage.isShowing()) shell.onDesktop(stage, mixerWindow);
    }

    private void watchLayer(Stage window) {
        window.setOnShown(e -> Platform.runLater(() -> {
            if (!window.isShowing()) return;
            shell.style(window);
            restoreDesktop();
        }));
        window.focusedProperty().addListener((o, before, focused) -> {
            if (focused && desktopLayer()) Platform.runLater(this::restoreDesktop);
        });
        window.iconifiedProperty().addListener((o, before, minimized) -> {
            if (minimized && desktopLayer()) Platform.runLater(() -> {
                if (desktopLayer() && window.isShowing()) {
                    window.setIconified(false);
                    restoreDesktop();
                }
            });
        });
    }

    private void applyLayer() {
        boolean top = "始终置顶".equals(settings.layer);
        if (mixerWindow != null && !top) mixerWindow.setAlwaysOnTop(false);
        stage.setAlwaysOnTop(top);
        if (mixerWindow != null && top) mixerWindow.setAlwaysOnTop(true);
        if (desktopLayer()) {
            restoreDesktop();
            // 退出置顶后 Glass 会在当前事件末尾调整原生顺序，下一次事件再校正一次。
            Platform.runLater(this::restoreDesktop);
            layerCheck.play();
        } else {
            layerCheck.stop();
            if (stage.isShowing()) stage.toFront();
            if (mixerWindow != null && mixerWindow.isShowing()) mixerWindow.toFront();
        }
    }

    private void toggleWidget() {
        if (!stage.isShowing()) { reveal(); return; }
        reopenAudio = audio.isVisible();
        openAudio(false);
        audio.pause();
        layerCheck.stop();
        stage.hide();
    }

    private void reveal() {
        if (!stage.isShowing()) {
            stage.show();
            applyLayer();
            audio.resume();
            fit();
            if (reopenAudio) openAudio(true);
        }
        if (!desktopLayer()) stage.toFront();
        else restoreDesktop();
    }

    private void home() {
        var area = Screen.getPrimary().getVisualBounds();
        settings.mainScreen = new Placement();
        settings.audioScreen = new Placement();
        settings.x = area.getMinX() + 40;
        settings.y = area.getMinY() + 60;
        settings.audioX = settings.x + 320;
        settings.audioY = settings.y;
        reveal();
        fit();
        fitAudio();
        save();
    }

    private void openAudio(boolean open) {
        if (settings.detached && open) {
            if (mixerWindow == null) createMixer();
            panel.getChildren().remove(audio);
            if (!floating.getChildren().contains(audio)) floating.getChildren().add(audio);
            audio.toggle(true);
            mixerWindow.setAlwaysOnTop("始终置顶".equals(settings.layer));
            mixerWindow.show();
            fitAudio();
            if (!desktopLayer()) mixerWindow.toFront();
            else restoreDesktop();
        } else {
            if (mixerWindow != null) mixerWindow.hide();
            if (!settings.detached) {
                floating.getChildren().remove(audio);
                if (!panel.getChildren().contains(audio)) panel.getChildren().add(audio);
            }
            audio.toggle(open);
        }
        fit();
    }

    private void createMixer() {
        mixerWindow = new Stage(StageStyle.TRANSPARENT);
        mixerWindow.initOwner(stage);
        mixerWindow.setTitle("DeviceWidget · 音量");
        mixerWindow.getIcons().addAll(stage.getIcons());
        watchLayer(mixerWindow);
        mixerWindow.setOnCloseRequest(e -> { e.consume(); openAudio(false); });
        floating.setPadding(new Insets(10));
        Label grip = Cards.label("⠿   音量", 13, "white");
        grip.setMaxWidth(Double.MAX_VALUE);
        grip.setCursor(Cursor.MOVE);
        HBox.setHgrow(grip, Priority.ALWAYS);
        grip.setOnMousePressed(e -> {
            movingAudio = e.isPrimaryButtonDown() && !settings.locked;
            offsetX = e.getScreenX() - mixerWindow.getX();
            offsetY = e.getScreenY() - mixerWindow.getY();
        });
        grip.setOnMouseDragged(e -> {
            if (!movingAudio) return;
            settings.audioX = e.getScreenX() - offsetX;
            settings.audioY = e.getScreenY() - offsetY;
            mixerWindow.setX(settings.audioX);
            mixerWindow.setY(settings.audioY);
        });
        grip.setOnMouseReleased(e -> {
            if (!movingAudio) return;
            movingAudio = false;
            if (!e.isStillSincePress()) dropped(true);
            fitAudio();
            save();
        });
        Button merge = new Button("合并");
        merge.setOnAction(e -> detach(false));
        Button close = new Button("×");
        close.setOnAction(e -> openAudio(false));
        var header = new HBox(6, grip, merge, close);
        header.setAlignment(Pos.CENTER_LEFT);
        floating.getChildren().add(header);
        var scene = transparentScene(floating);
        scene.getStylesheets().addAll(stage.getScene().getStylesheets());
        scene.setOnScroll(e -> {
            if (!e.isControlDown()) return;
            settings.audioScale = Math.max(50, Math.min(250, settings.audioScale + (e.getDeltaY() > 0 ? 10 : -10)));
            fitAudio();
            save();
        });
        mixerWindow.setScene(scene);
        audioGrip = new ResizeGrip(mixerWindow, floating, settings, true, () -> { dropped(true); fitAudio(); save(); });
    }

    private void detach(boolean detached) {
        settings.detached = detached;
        openAudio(true);
        save();
    }

    private void fitAudio() {
        if (mixerWindow != null && mixerWindow.isShowing() && !movingAudio) place(true);
    }

    private void dropped(boolean detached) {
        Stage window = detached ? mixerWindow : stage;
        Placement placement = detached ? settings.audioScreen : settings.mainScreen;
        double x = window.getX(), y = window.getY();
        placement.select(Placement.screens(), x, y, window.getWidth(), window.getHeight(), true);
        if (detached) {
            settings.audioX = x;
            settings.audioY = y;
        } else {
            settings.x = x;
            settings.y = y;
        }
    }

    private void place(boolean detached) {
        Stage window = detached ? mixerWindow : stage;
        VBox surface = detached ? floating : panel;
        ResizeGrip grip = detached ? audioGrip : mainGrip;
        Placement placement = detached ? settings.audioScreen : settings.mainScreen;
        double x = detached ? settings.audioX : settings.x;
        double y = detached ? settings.audioY : settings.y;
        double scale = (detached ? settings.audioScale : settings.scale) / 100.0;
        surface.applyCss();
        surface.autosize();
        double w = surface.getWidth(), h = surface.getHeight();
        var area = placement.select(Placement.screens(), x, y, w * scale, h * scale, false);
        double factor = Math.min(scale, Math.min(area.getWidth() / w, area.getHeight() / h));
        surface.getTransforms().setAll(new Scale(factor, factor));
        grip.position();
        window.sizeToScene();
        window.setX(Placement.coordinate(x, w * factor, area.getMinX(), area.getMaxX(), placement.horizontal));
        window.setY(Placement.coordinate(y, h * factor, area.getMinY(), area.getMaxY(), placement.vertical));
        grip.position();
    }

    private VBox dashboard(Pane rows) {
        Label seal = new Label("♫");
        seal.getStyleClass().add("music-seal");
        HBox caption = new HBox(9, seal, new Label("声音与外设"));
        caption.setAlignment(Pos.CENTER_LEFT);
        audio.summary.getStyleClass().setAll("label", "big-volume");
        audio.destination.getStyleClass().setAll("label", "destination");
        audio.destination.setMaxWidth(155);
        Label hint = new Label("Sonar  ›");
        hint.getStyleClass().add("subtle");
        var left = new VBox(8, caption, audio.summary, new VBox(2, audio.destination, hint));
        left.setAlignment(Pos.CENTER_LEFT);
        left.setPrefWidth(156);
        left.setCursor(Cursor.HAND);
        left.setOnMouseClicked(e -> {
            if (e.isStillSincePress() && e.getButton() == javafx.scene.input.MouseButton.PRIMARY) openAudio(!audio.isVisible());
        });
        draggable(left);
        var content = new HBox(20, left, rows);
        content.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(rows, Priority.ALWAYS);
        return new VBox(content);
    }

    private void draggable(Node handle) {
        handle.setOnMousePressed(e -> {
            moving = e.isPrimaryButtonDown() && !settings.locked;
            offsetX = e.getScreenX() - stage.getX();
            offsetY = e.getScreenY() - stage.getY();
        });
        handle.setOnMouseDragged(e -> {
            if (!moving) return;
            stage.setX(e.getScreenX() - offsetX);
            stage.setY(e.getScreenY() - offsetY);
        });
        handle.setOnMouseReleased(e -> {
            if (!moving) return;
            moving = false;
            if (!e.isStillSincePress()) dropped(false);
            fit();
            save();
        });
    }

    private HBox header() {
        Label handle = Cards.label("⠿   外设", 13, "#b9c9de");
        handle.setMaxWidth(Double.MAX_VALUE);
        handle.setPadding(new Insets(6));
        handle.setCursor(settings.locked ? Cursor.DEFAULT : Cursor.MOVE);
        HBox.setHgrow(handle, Priority.ALWAYS);
        draggable(handle);
        Button sound = new Button("音量");
        sound.setOnAction(e -> openAudio(!audio.isVisible()));
        Button more = new Button("•••");
        more.setOnAction(e -> {
            var bounds = more.localToScreen(more.getBoundsInLocal());
            showMenu(bounds.getMinX(), bounds.getMaxY());
        });
        for (Button button : List.of(sound, more)) {
            button.getStyleClass().add("toolbar-button");
        }
        HBox row = new HBox(6, handle, sound, more);
        row.setAlignment(Pos.CENTER_LEFT);
        row.setOpacity(panel.isHover() ? 1 : .55);
        panel.setOnMouseEntered(e -> row.setOpacity(1));
        panel.setOnMouseExited(e -> row.setOpacity(.55));
        return row;
    }

    // 扫描结果按偏好排序后比较。键盘换接口时只替换键盘节点，鼠标、混音器和焦点保持原位。
    private boolean refreshCards(List<Device> next) {
        if (devices.equals(next)) return true;
        for (Device device : next) {
            if (!settings.order.contains(device.id())) settings.order.add(device.id());
        }
        var visible = next.stream().filter(settings::visible)
                .sorted(Comparator.comparingInt(d -> settings.order.indexOf(d.id()))).toList();
        if (visible.isEmpty() || cards.isEmpty()) return false;
        // 只移除已经离开的设备。即使键盘切换过程中短暂缺席，也保留鼠标节点。
        var ids = visible.stream().map(Device::id).toList();
        boolean resized = cards.removeIf(card -> !ids.contains(card.getUserData()));
        deviceLayout.getChildren().removeIf(card -> !ids.contains(card.getUserData()));
        for (int i = 0; i < visible.size(); i++) {
            Device current = visible.get(i);
            if (i >= cards.size() || !current.id().equals(cards.get(i).getUserData())) {
                Region added = createCard(current);
                deviceLayout.getChildren().add(i, added);
                cards.add(i, added);
                resized = true;
                continue;
            }
            Device old = devices.stream().filter(d -> d.id().equals(current.id())).findFirst().orElseThrow();
            if (current.equals(old)) continue;
            if (current.name().equals(old.name()) && current.type().equals(old.type())
                    && EarLevels.sameIcons(current.ears(), old.ears()) && current.link().equals(old.link())
                    && Objects.equals(current.battery(), old.battery()) && current.charging() == old.charging()
                    && (!settings.showRuntime || Objects.equals(current.hours(), old.hours())) && current.waiting() == old.waiting()) {
                Cards.updateTip(cards.get(i), current, settings.aliases.getOrDefault(current.id(), current.name()));
            } else {
                Region replacement = createCard(current);
                deviceLayout.getChildren().set(i, replacement);
                cards.set(i, replacement);
                resized = true;
            }
        }
        if (resized) fit();
        return true;
    }

    private Region createCard(Device device) {
        Region card = Cards.create(device, settings.aliases.getOrDefault(device.id(), device.name()), settings.layout, settings.showRuntime);
        card.setUserData(device.id());
        card.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2 && e.isStillSincePress() && e.getButton() == javafx.scene.input.MouseButton.PRIMARY) rename(device);
        });
        card.setOnMouseDragged(e -> { if (e.isPrimaryButtonDown() && !settings.locked) card.setOpacity(.55); });
        card.setOnMouseReleased(e -> {
            card.setOpacity(1);
            if (settings.locked || e.isStillSincePress() || e.getButton() != javafx.scene.input.MouseButton.PRIMARY) return;
            for (Region target : cards) {
                if (target != card && target.localToScreen(target.getBoundsInLocal()).contains(e.getScreenX(), e.getScreenY())) {
                    int index = settings.order.indexOf(target.getUserData());
                    settings.order.remove(device.id());
                    settings.order.add(index, device.id());
                    update();
                    break;
                }
            }
        });
        return card;
    }

    private void render() {
        glass();
        panel.setMinWidth(220);
        boolean desktop = settings.layout.equals("桌面");
        panel.getChildren().clear();
        if (!desktop) panel.getChildren().add(header());
        if (!status.getText().isEmpty()) panel.getChildren().add(status);
        Pane layout = desktop ? new VBox(9) : settings.layout.equals("纵向") ? new VBox(2) : new HBox(4);
        deviceLayout = layout;
        cards.clear();
        for (Device device : devices) {
            if (!settings.order.contains(device.id())) settings.order.add(device.id());
        }
        devices.stream().filter(settings::visible).sorted(Comparator.comparingInt(d -> settings.order.indexOf(d.id())))
                .forEach(device -> {
                    Region card = createCard(device);
                    layout.getChildren().add(card);
                    cards.add(card);
                });
        if (cards.isEmpty() && !scanning) layout.getChildren().add(Cards.label("暂无外设 · 右键管理设备", 12, "#b3c5da"));
        if (layout instanceof HBox box) box.setAlignment(Pos.CENTER);
        panel.getChildren().add(desktop ? dashboard(layout) : layout);
        if (!settings.detached) panel.getChildren().add(audio);
        fit();
    }

    private void fit() {
        if (!moving) place(false);
    }

    private void rename(Device device) {
        Stage dialog = new Stage(StageStyle.TRANSPARENT);
        dialog.initOwner(stage);
        dialog.initModality(Modality.WINDOW_MODAL);
        Label title = new Label("设备名称");
        title.getStyleClass().add("dialog-title");
        TextField field = new TextField(settings.aliases.getOrDefault(device.id(), device.name()));
        field.setPromptText(device.name());
        Button cancel = new Button("取消");
        cancel.setCancelButton(true);
        cancel.setOnAction(e -> dialog.close());
        Button apply = new Button("保存");
        apply.setDefaultButton(true);
        apply.getStyleClass().add("primary");
        apply.setOnAction(e -> {
            String name = field.getText().strip();
            if (name.isBlank()) settings.aliases.remove(device.id());
            else settings.aliases.put(device.id(), name);
            dialog.close();
            update();
        });
        HBox actions = new HBox(8, cancel, apply);
        actions.setAlignment(Pos.CENTER_RIGHT);
        VBox body = new VBox(12, title, field, new Label("留空可恢复设备原名"), actions);
        body.setPrefWidth(300);
        body.getStyleClass().addAll("glass", "dark", "rename-box");
        Scene scene = transparentScene(body);
        scene.getStylesheets().addAll(stage.getScene().getStylesheets());
        dialog.setScene(scene);
        dialog.setOnShown(e -> {
            field.requestFocus();
            field.selectAll();
        });
        dialog.show();
    }

    private CheckMenuItem choice(String title, boolean selected, Runnable action) {
        CheckMenuItem option = new CheckMenuItem(title);
        option.setSelected(selected);
        option.setOnAction(e -> action.run());
        return option;
    }

    private Label menuIcon(String symbol) {
        Label icon = new Label(symbol);
        icon.setStyle("-fx-font-family:'Segoe UI Symbol';-fx-font-size:15px;");
        icon.setMinWidth(16);
        return icon;
    }

    private MenuItem item(String name, Runnable action) {
        MenuItem option = new MenuItem(name);
        option.setOnAction(e -> action.run());
        return option;
    }

    private CheckMenuItem startupOption() {
        CheckMenuItem option = new CheckMenuItem("开机自启");
        try {
            // 每次打开菜单重新读取，避免系统设置被外部修改后仍显示旧勾选状态。
            option.setSelected(DesktopShell.startupEnabled());
        } catch (RuntimeException error) {
            option.setText("开机自启（读取失败）");
            option.setOnAction(e -> new Alert(Alert.AlertType.ERROR, error.getMessage()).show());
            return option;
        }
        option.setOnAction(e -> {
            try {
                DesktopShell.setStartup(option.isSelected());
            } catch (RuntimeException error) {
                option.setSelected(!option.isSelected());
                new Alert(Alert.AlertType.ERROR, "开机自启设置失败：" + error.getMessage()).show();
            }
        });
        return option;
    }

    private void showMenu(double x, double y) {
        if (menu != null) menu.hide();
        Menu visible = new Menu("显示设备");
        for (Device device : devices) {
            CheckMenuItem check = new CheckMenuItem(device.name() + " · " + device.type());
            check.setSelected(settings.visible(device));
            check.setOnAction(e -> { settings.visibility.put(device.id(), check.isSelected()); update(); });
            visible.getItems().add(check);
        }
        Menu layouts = new Menu("布局 · " + settings.layout);
        for (String name : List.of("桌面", "极简", "纵向", "横向", "卡片")) {
            layouts.getItems().add(choice(name, name.equals(settings.layout), () -> { settings.layout = name; update(); }));
        }
        Menu theme = new Menu("外观 · " + settings.theme);
        for (String mode : List.of("烟灰", "自动", "浅色", "深色")) {
            theme.getItems().add(choice(mode, mode.equals(settings.theme), () -> { settings.theme = mode; glass(); save(); }));
        }
        Label percent = new Label("不透明度 " + settings.opacity + "%");
        Slider opacity = new Slider(0, 100, settings.opacity);
        opacity.valueProperty().addListener((o, old, value) -> {
            settings.opacity = value.intValue();
            percent.setText("不透明度 " + settings.opacity + "%");
            glass();
        });
        theme.getItems().add(new CustomMenuItem(new VBox(6, percent, opacity), false));
        theme.setOnHidden(e -> save());
        visible.setGraphic(menuIcon("▤"));
        layouts.setGraphic(menuIcon("▦"));
        theme.setGraphic(menuIcon("◐"));
        Menu advanced = audio.gainMenu();
        advanced.setGraphic(menuIcon("♪"));
        var mixerSwitch = choice("显示 GG 混音器", settings.showMixer, () -> {
            audio.showMixer(!settings.showMixer);
            fit();
            fitAudio();
        });
        Menu layer = new Menu("显示层级 · " + settings.layer);
        for (String mode : Settings.LAYERS) {
            layer.getItems().add(choice(mode, mode.equals(settings.layer), () -> {
                settings.layer = mode;
                applyLayer();
                save();
            }));
        }
        var runtime = choice("显示预计续航", settings.showRuntime, () -> {
            settings.showRuntime = !settings.showRuntime;
            update();
        });
        menu = new ContextMenu(visible, layouts, theme, layer, runtime, mixerSwitch, advanced,
                item(settings.detached ? "合并音量面板" : "独立音量面板", () -> detach(!settings.detached)),
                item("放大   +", () -> zoom(10)), item("缩小   −", () -> zoom(-10)),
                item("恢复 100%", () -> { settings.scale = 100; update(); }),
                item(settings.locked ? "解锁位置与排序" : "锁定位置与排序", () -> { settings.locked = !settings.locked; update(); fitAudio(); }),
                startupOption(), new SeparatorMenuItem(), item("刷新设备", () -> { monitor.request(0); if (audio.isVisible()) audio.refresh(); }),
                item("退出", Platform::exit));
        if (trayAvailable) menu.getItems().add(menu.getItems().size() - 1, item("隐藏至托盘", this::toggleWidget));
        menu.show(stage, x, y);
    }

    private void zoom(int delta) {
        settings.scale = Math.max(50, Math.min(250, settings.scale + delta));
        update();
    }
    private void update() { render(); save(); }
    private void save() {
        try { settings.save(); }
        catch (IOException error) { new Alert(Alert.AlertType.ERROR, "配置保存失败 " + error.getMessage()).show(); }
    }
    @Override public void stop() throws IOException {
        layerCheck.stop();
        if (audio != null) audio.shutdown();
        shell.close();
        if (monitor != null) monitor.close();
        if (instance != null) instance.close();
    }
}









