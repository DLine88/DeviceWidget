package com.zhaojq.widget;

import javafx.animation.FadeTransition;
import javafx.geometry.Rectangle2D;
import javafx.scene.Cursor;
import javafx.scene.Group;
import javafx.scene.control.Label;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.SVGPath;
import javafx.stage.Stage;
import javafx.util.Duration;

/** 按屏幕可用区选择朝内的角，拖动期间冻结方向和对角坐标。 */
final class ResizeGrip {
    private final Stage window;
    private final VBox surface;
    private final Settings settings;
    private final boolean detached;
    private final StackPane grip = new StackPane();
    private final Label percent = new Label();
    private final FadeTransition fade = new FadeTransition(Duration.millis(140), grip);
    private boolean left, top, dragging;
    private double anchorX, anchorY, startX, startY, initial;
    private Rectangle2D area;

    ResizeGrip(Stage window, VBox surface, Settings settings, boolean detached, Runnable save) {
        this.window = window;
        this.surface = surface;
        this.settings = settings;
        this.detached = detached;
        Group root = (Group) window.getScene().getRoot();
        SVGPath lines = new SVGPath();
        lines.setContent("M1 11 L11 1 M6 11 L11 6");
        lines.setStroke(Color.WHITE);
        lines.setStrokeWidth(1.7);
        lines.setFill(null);
        grip.getChildren().add(lines);
        grip.setManaged(false);
        grip.resize(23, 23);
        grip.setOpacity(0);
        grip.setPickOnBounds(true);
        percent.setManaged(false);
        percent.setVisible(false);
        percent.setMouseTransparent(true);
        percent.getStyleClass().add("size-hint");
        root.getChildren().addAll(grip, percent);
        root.hoverProperty().addListener((o, old, hover) -> {
            if (!dragging) show(hover);
        });
        grip.setOnMousePressed(e -> {
            if (settings.locked || !e.isPrimaryButtonDown()) return;
            dragging = true;
            startX = e.getScreenX();
            startY = e.getScreenY();
            initial = surface.getBoundsInParent().getWidth() / surface.getWidth();
            anchorX = window.getX() + (left ? surface.getWidth() * initial : 0);
            anchorY = window.getY() + (top ? surface.getHeight() * initial : 0);
            e.consume();
        });
        grip.setOnMouseDragged(e -> {
            if (!dragging || settings.locked) return;
            double dx = (e.getScreenX() - startX) * (left ? -1 : 1);
            double dy = (e.getScreenY() - startY) * (top ? -1 : 1);
            double w = surface.getWidth(), h = surface.getHeight();
            // 将鼠标位移投影到对角线，避免只水平拖动时高度突变。
            resize(initial + (dx * w + dy * h) / (w * w + h * h));
            e.consume();
        });
        grip.setOnMouseReleased(e -> {
            if (!dragging) return;
            if (e.getClickCount() == 2 && e.isStillSincePress()) resize(1);
            dragging = false;
            percent.setVisible(false);
            position();
            show(root.isHover());
            save.run();
            e.consume();
        });
    }

    private void show(boolean hover) {
        fade.stop();
        fade.setToValue(hover && !settings.locked ? .9 : 0);
        fade.playFromStart();
    }

    void position() {
        double w = surface.getBoundsInParent().getWidth(), h = surface.getBoundsInParent().getHeight();
        if (!dragging) {
            Placement placement = detached ? settings.audioScreen : settings.mainScreen;
            area = placement.select(Placement.screens(), window.getX(), window.getY(), w, h, false);
            left = window.getX() + w / 2 > area.getMinX() + area.getWidth() * .55;
            top = window.getY() + h / 2 > area.getMinY() + area.getHeight() * .55;
        }
        grip.setVisible(!settings.locked);
        if (!dragging && !settings.locked && surface.getScene().getRoot().isHover()) show(true);
        grip.setCursor(left == top ? Cursor.NW_RESIZE : Cursor.NE_RESIZE);
        grip.setScaleX(left ? -1 : 1);
        grip.setScaleY(top ? -1 : 1);
        grip.relocate(left ? 3 : w - 26, top ? 3 : h - 26);
    }

    private void resize(double desired) {
        double availableX = left ? anchorX - area.getMinX() : area.getMaxX() - anchorX;
        double availableY = top ? anchorY - area.getMinY() : area.getMaxY() - anchorY;
        double max = Math.min(availableX / surface.getWidth(), availableY / surface.getHeight());
        int scale = Math.max(50, Math.min(250, (int) Math.round(Math.min(max, desired) * 100)));
        double factor = Math.min(max, scale / 100.0);
        double w = surface.getWidth() * factor, h = surface.getHeight() * factor;
        double x = left ? anchorX - w : anchorX;
        double y = top ? anchorY - h : anchorY;
        if (detached) {
            settings.audioScale = scale;
            settings.audioX = x;
            settings.audioY = y;
        } else {
            settings.scale = scale;
            settings.x = x;
            settings.y = y;
        }
        surface.getTransforms().setAll(new javafx.scene.transform.Scale(factor, factor));
        percent.setText(Math.round(factor * 100) + "%");
        percent.setVisible(true);
        percent.applyCss();
        percent.autosize();
        percent.relocate((w - percent.getWidth()) / 2, (h - percent.getHeight()) / 2);
        position();
        window.sizeToScene();
        window.setX(x);
        window.setY(y);
    }
}
