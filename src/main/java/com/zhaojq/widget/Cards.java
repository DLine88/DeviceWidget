package com.zhaojq.widget;

import javafx.geometry.*;

import javafx.scene.*;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.shape.*;
import javafx.util.Duration;

/** 由模型创建一张设备卡。图形使用路径描边，避免依赖 Windows 的 Emoji 字体。 */
final class Cards {
    static Region create(Device device, String name, String layout) {
        return create(device, name, layout, false);
    }

    private static Label runtimeLabel(Double hours, int size) {
        String text = hours == null ? "— h" : String.format(java.util.Locale.ROOT, "%.1f h", hours);
        Label value = label(text, size, "white");
        value.setOpacity(.78);
        return value;
    }

    static Region create(Device device, String name, String layout, boolean showRuntime) {
        Label runtime = null;
        if (showRuntime && device.battery() != null) {
            runtime = runtimeLabel(device.hours(), 11);
        }
        String path = switch (device.type()) {
            case "耳机" -> "M3 16 V12 A9 9 0 0 1 21 12 V16 M3 14 Q3 12 7 12 V20 Q3 21 3 17 Z M21 14 Q21 12 17 12 V20 Q21 21 21 17 Z";
            case "鼠标" -> "M5 10 A7 7 0 0 1 19 10 V15 A7 7 0 0 1 5 15 Z M12 7 V10";
            default -> "M2 5 H22 V19 H2 Z M6 9 h.2 M10 9 h.2 M14 9 h.2 M18 9 h.2 M6 12 h.2 M10 12 h.2 M14 12 h.2 M18 12 h.2 M8 15 h8";
        };
        SVGPath icon = new SVGPath();
        icon.setContent(path);
        icon.setFill(null);
        icon.setStrokeWidth(1.9);
        icon.setStrokeLineCap(StrokeLineCap.ROUND);
        icon.getStyleClass().add("glyph");
        EarLevels ears = device.ears();
        if (ears != null && ears.single()) {
            icon.setContent(BUD);
            icon.setScaleX(budDirection(EarLevels.active(ears.left())));
        }
        boolean dual = ears != null && ears.dual();
        int percent = device.battery() == null ? -1 : device.battery();
        if (layout.equals("桌面")) {
            String color = switch (device.type()) {
                case "耳机" -> "#a66051";
                case "鼠标" -> "#57758b";
                default -> "#73894a";
            };
            icon.setScaleX(icon.getScaleX() * .78);
            icon.setScaleY(.78);
            icon.getStyleClass().add("white-icon");
            StackPane seal = new StackPane(new Circle(14, Color.web(color)), icon);
            Label title = new Label(name);
            title.setMinWidth(0);
            title.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(title, Priority.ALWAYS);
            Label amount = new Label(reading(device));
            amount.setMinWidth(Region.USE_PREF_SIZE);
            amount.getStyleClass().add("reading");
            batteryStyle(device, amount, null);
            Node text = title;
            if (dual) {
                HBox sides = new HBox(10, side(ears, true, false, showRuntime), side(ears, false, false, showRuntime));
                VBox lines = new VBox(1, title, sides);
                lines.setMinWidth(0);
                HBox.setHgrow(lines, Priority.ALWAYS);
                text = lines;
            }
            Node reading = amount;
            if (runtime != null) {
                VBox values = new VBox(1, amount, runtime);
                values.setAlignment(Pos.CENTER_RIGHT);
                reading = values;
            }
            HBox row = new HBox(7, seal, text, connection(device), reading);
            row.setPrefSize(248, dual ? 55 : 46);
            row.setAlignment(Pos.CENTER_LEFT);
            row.getStyleClass().add("device-row");
            row.setCursor(Cursor.HAND);
            tooltip(row, device, name);
            return row;
        }
        Circle track = new Circle(23, Color.TRANSPARENT);
        track.setStrokeWidth(4);
        track.getStyleClass().add("ring");
        Arc arc = new Arc(0, 0, 23, 23, 90, -3.6 * Math.max(0, percent));
        arc.setType(ArcType.OPEN);
        arc.setFill(null);
        arc.setStrokeWidth(4);
        arc.setStrokeLineCap(StrokeLineCap.ROUND);
        arc.setStroke(Color.web(batteryColor(device)));
        arc.setVisible(percent > 0);
        // Arc 的可见包围盒随百分比改变，使用固定圆心绘制，避免短弧偏移。
        Group ring = new Group(track, arc);
        if (device.charging() && !device.waiting() && percent >= 0 && percent < 100) {
            arc.setStrokeLineCap(StrokeLineCap.BUTT);
            chargingFill(ring, percent);
        }
        StackPane badge = new StackPane(ring, icon);
        badge.setMinSize(54, 54);
        badge.setMaxSize(54, 54);
        Label title = label(name, 12, "#f4f6fb");
        boolean compact = layout.equals("极简");
        boolean tile = compact || layout.equals("卡片");
        title.setMinWidth(0);
        title.setMaxWidth(tile ? 120 : 190);
        if (layout.equals("卡片")) {
            title.setAlignment(Pos.CENTER);
            title.setEllipsisString("…");
            title.setTextOverrun(OverrunStyle.ELLIPSIS);
        }
        Label info = label(reading(device), tile ? 15 : 12, "#aebaca");
        info.setGraphic(connection(device));
        info.setGraphicTextGap(5);
        info.getStyleClass().add("amount");
        Node head = badge;
        if (dual) {
            HBox pair = new HBox(4, side(ears, true, true, showRuntime), badge, side(ears, false, true, showRuntime));
            pair.setAlignment(Pos.CENTER);
            head = pair;
        }
        Pane card;
        if (tile) {
            VBox box = new VBox(5, head, info);
            if (runtime != null) box.getChildren().add(runtime);
            if (!compact) box.getChildren().add(title);
            box.setAlignment(Pos.CENTER);
            box.setPrefWidth(compact && !dual ? 81 : 140);
            card = box;
        } else {
            VBox values = new VBox(4, title, info);
            if (runtime != null) values.getChildren().add(runtime);
            HBox box = new HBox(12, head, values);
            box.setAlignment(Pos.CENTER_LEFT);
            if (layout.equals("纵向")) box.setPrefWidth(275);
            card = box;
        }
        batteryStyle(device, info, percent == 0 && !device.charging() ? track : arc);
        card.setPadding(new Insets(5, 6, 5, 6));
        card.setCursor(Cursor.HAND);
        card.setStyle("-fx-background-color:transparent; -fx-background-radius:12;");
        card.setOnMouseEntered(e -> card.setStyle("-fx-background-color:#ffffff12; -fx-background-radius:12;"));
        card.setOnMouseExited(e -> card.setStyle("-fx-background-color:transparent; -fx-background-radius:12;"));
        tooltip(card, device, name);
        return card;
    }

    private static final String BUD = "M6 3 Q1 3 1 8 Q1 12 6 12 H9 V20 Q9 23 13 22 L14 10 Q14 3 6 3 Z M4 6 V9 M9 7 H11";

    // 保留真实电量弧，只动画填充余量。平头端点让 99% 时的缺口仍然可见。
    private static void chargingFill(Group ring, int percent) {
        double sweep = 3.6 * percent;
        Arc fill = new Arc(0, 0, 23, 23, 90 - sweep, 0);
        fill.setFill(null);
        fill.setStroke(Color.web("#72ffb3"));
        fill.setStrokeLineCap(StrokeLineCap.BUTT);
        fill.setStrokeWidth(4);
        fill.setMouseTransparent(true);
        ring.getChildren().add(fill);
        var motion = new javafx.animation.Transition() {
            {
                setCycleDuration(Duration.millis(2300));
                setInterpolator(javafx.animation.Interpolator.LINEAR);
                setCycleCount(INDEFINITE);
            }

            @Override protected void interpolate(double progress) {
                // 前 2 秒匀速填满，最后 300 毫秒保持满环，下一轮自动回到真实电量。
                double fraction = Math.min(1, progress * 2300 / 2000);
                fill.setLength(-(360 - sweep) * fraction);
            }
        };
        animateWhileVisible(fill, motion);
    }

    private static void animateWhileVisible(Node node, javafx.animation.Animation motion) {
        javafx.beans.value.ChangeListener<Boolean> showing = (o, before, visible) -> {
            if (visible) motion.play();
            else motion.stop();
        };
        javafx.beans.value.ChangeListener<javafx.stage.Window> window = (o, before, after) -> {
            if (before != null) before.showingProperty().removeListener(showing);
            motion.stop();
            if (after != null) {
                after.showingProperty().addListener(showing);
                if (after.isShowing()) motion.play();
            }
        };
        node.sceneProperty().addListener((o, before, after) -> {
            if (before != null) before.windowProperty().removeListener(window);
            if (after != null) after.windowProperty().addListener(window);
            window.changed(null, before == null ? null : before.getWindow(), after == null ? null : after.getWindow());
        });
    }

    // 原始耳机轮廓的出音口朝左。按正面视角让两侧出音口朝内，单耳主图和双耳小图共用方向。
    private static int budDirection(boolean left) {
        return left ? -1 : 1;
    }

    private static Node side(EarLevels ears, boolean left, boolean vertical, boolean showRuntime) {
        int level = left ? ears.left() : ears.right();
        SVGPath bud = new SVGPath();
        bud.setContent(BUD);
        bud.setFill(null);
        bud.setStrokeWidth(2);
        bud.getStyleClass().add("glyph");
        bud.setScaleX(.65 * budDirection(left));
        bud.setScaleY(.65);
        Label amount = label(level + "%", 10, "white");
        HBox symbol = new HBox(1, bud, label(left ? "L" : "R", 10, "white"));
        symbol.setAlignment(Pos.CENTER);
        batteryStyle(level, false, false, amount, null);
        Label time = showRuntime ? runtimeLabel(left ? ears.leftHours() : ears.rightHours(), 9) : null;
        if (vertical) {
            VBox stack = new VBox(1, symbol, amount);
            if (showRuntime) {
                stack.getChildren().add(time);
                stack.setPrefWidth(33);
            }
            stack.setAlignment(Pos.CENTER);
            return stack;
        }
        HBox inline = new HBox(2, symbol, showRuntime ? new VBox(0, amount, time) : amount);
        inline.setAlignment(Pos.CENTER_LEFT);
        return inline;
    }

    static String batteryColor(Device device) {
        return batteryColor(device.battery(), device.charging(), device.waiting());
    }

    private static String batteryColor(Integer level, boolean charging, boolean waiting) {
        if (waiting || level == null) return "#b3bdc6";
        if (charging || level > 40) return "#34df91";
        return level >= 20 ? "#ffad43" : "#ff6269";
    }

    private static void batteryStyle(Device device, Label amount, Shape ring) {
        batteryStyle(device.battery(), device.charging(), device.waiting(), amount, ring);
    }

    private static void batteryStyle(Integer level, boolean charging, boolean waiting, Label amount, Shape ring) {
        String color = batteryColor(level, charging, waiting);
        amount.setStyle(amount.getStyle() + "-fx-text-fill:" + color + ";");
        if (ring != null && Integer.valueOf(0).equals(level)) ring.setStyle("-fx-stroke:" + color + ";");
        if (level == null || level >= 20 || charging || waiting) return;
        // 一秒淡出、一秒淡入。卡片移出场景时停止定时动画，避免旧节点常驻内存。
        var pulse = new javafx.animation.FadeTransition(Duration.seconds(1), amount);
        pulse.setFromValue(1);
        pulse.setToValue(.38);
        pulse.setAutoReverse(true);
        pulse.setCycleCount(javafx.animation.Animation.INDEFINITE);
        if (ring != null) ring.opacityProperty().bind(amount.opacityProperty());
        animateWhileVisible(amount, pulse);
    }

    private static String reading(Device device) {
        if (device.battery() == null) return "—";
        EarLevels ears = device.ears();
        if (ears != null && ears.single()) return (EarLevels.active(ears.left()) ? "L " : "R ") + device.battery() + "%";
        return (device.charging() ? "ϟ " : "") + device.battery() + "%";
    }

    private static Node connection(Device device) {
        String path = switch (device.link()) {
            case "蓝牙" -> "M3 4 L11 11 L7 14 V1 L11 4 L3 11";
            case "USB" -> "M5 1 V4 M10 1 V4 M3 4 H12 V7 Q12 10 8 10 H7 Q3 10 3 7 Z M7.5 10 V14";
            case "闪联器", "2.4G 接收器" -> "M2 4 Q7.5 -1 13 4 M4.5 6 Q7.5 3.5 10.5 6 M5 8 H10 V14 H5 Z M7 11 H8";
            default -> "M2 3 H13 V11 H2 Z M5 14 H10";
        };
        SVGPath mark = new SVGPath();
        mark.setContent(path);
        mark.setFill(null);
        mark.setStrokeWidth(1.35);
        mark.setStrokeLineCap(StrokeLineCap.ROUND);
        mark.setStrokeLineJoin(StrokeLineJoin.ROUND);
        mark.getStyleClass().add("glyph");
        mark.setOpacity(.82);
        StackPane icon = new StackPane(mark);
        icon.setMinSize(16, 16);
        icon.setMaxSize(16, 16);
        if (device.waiting()) {
            // 月牙只表示暂时无应答，连接类型仍可从提示中查看。
            mark.setContent("M6 1 A7 7 0 1 0 14 10 A8 8 0 0 1 6 1 Z");
        }
        return icon;
    }

    private static void tooltip(Region card, Device device, String name) {
        Tooltip tip = new Tooltip();
        tip.setShowDelay(Duration.millis(350));
        Tooltip.install(card, tip);
        card.getProperties().put(Tooltip.class, tip);
        card.getProperties().put(Device.class, device);
        tip.setOnShowing(e -> renderTip(tip, (Device) card.getProperties().get(Device.class), name));
    }

    static void updateTip(Region card, Device device, String name) {
        card.getProperties().put(Device.class, device);
        Tooltip tip = (Tooltip) card.getProperties().get(Tooltip.class);
        if (tip.isShowing()) renderTip(tip, device, name);
    }

    private static void renderTip(Tooltip tip, Device device, String name) {
        String detail = name + "\n" + device.type() + " · " + device.status();
        if (device.source() != null) detail += "\n续航来源 · " + device.source();
        if (device.ears() != null) detail += "\n" + device.ears().detail();
        if (device.battery() == null) detail += "\n暂无可用电量数据";
        else if (device.readAt() > 0) {
            var time = java.time.Instant.ofEpochMilli(device.readAt()).atZone(java.time.ZoneId.systemDefault());
            detail += "\n最近读取 " + time.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss"))
                    + " · " + device.battery() + "%";
        }
        tip.setText(detail + "\n拖动排序 · 双击改名");
    }

    static Label label(String text, int size, String color) {
        Label label = new Label(text);
        label.setStyle("-fx-font-size:" + size + "px;");
        label.setMinWidth(Region.USE_PREF_SIZE);
        return label;
    }
}





