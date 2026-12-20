package com.zhaojq.widget;

import javafx.application.Platform;
import javafx.scene.control.TextField;
import javafx.scene.control.TextFormatter;
import javafx.scene.input.KeyCode;
import java.util.function.IntConsumer;

/** 编辑期间暂停外部回填，避免系统刷新或切换通道时把旧数字写入新设备。 */
final class PercentField extends TextField {
    private int current;
    private boolean editing;
    private final IntConsumer commit;

    PercentField(IntConsumer commit) {
        this.commit = commit;
        setFocusTraversable(false);
        setPrefWidth(58);
        setMinWidth(54);
        setMaxWidth(62);
        setAlignment(javafx.geometry.Pos.CENTER);
        setTextFormatter(new TextFormatter<String>(change -> {
            String s = change.getControlNewText();
            return !editing || s.matches("[0-9]{0,3}%?") ? change : null;
        }));
        focusedProperty().addListener((o, old, focused) -> {
            if (focused) {
                editing = true;
                setText(String.valueOf(current));
                Platform.runLater(this::selectAll);
            } else finish(true);
        });
        setOnMouseClicked(e -> selectAll());
        setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE || e.getCode() == KeyCode.ENTER) {
                finish(e.getCode() == KeyCode.ENTER);
                getParent().requestFocus();
                e.consume();
            }
        });
        setOnScroll(e -> {
            if (e.isControlDown() || e.getDeltaY() == 0) return;
            if (editing) { finish(false); getParent().requestFocus(); }
            commit.accept(Math.max(0, Math.min(100, current + (e.getDeltaY() > 0 ? 1 : -1))));
            e.consume();
        });
        unavailable("—");
    }

    private void finish(boolean submit) {
        if (!editing) return;
        editing = false;
        String digits = getText().replace("%", "");
        int next = submit && !digits.isEmpty() ? Math.min(100, Integer.parseInt(digits)) : current;
        show(current);
        if (next != current) commit.accept(next);
    }

    void show(int percent) {
        if (editing) return;
        current = percent;
        setDisable(false);
        setText(percent + "%");
    }

    void unavailable(String message) {
        editing = false;
        setDisable(true);
        setText(message);
    }
}
