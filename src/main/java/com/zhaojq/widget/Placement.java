package com.zhaojq.widget;

import javafx.geometry.Rectangle2D;
import javafx.stage.Screen;
import java.util.List;

/** 屏幕坐标统一使用 JavaFX 逻辑像素。仅拖动松手时重新选屏，布局变化沿用保存的工作区。 */
final class Placement {
    private static final double SNAP = 12;
    double originX, originY;
    boolean assigned;
    int horizontal, vertical; // -1 左/上，1 右/下，0 自由放置

    static List<Rectangle2D> screens() {
        return Screen.getScreens().stream().map(Screen::getVisualBounds).toList();
    }

    private boolean matches(Rectangle2D area) {
        return assigned && area.getMinX() == originX && area.getMinY() == originY;
    }

    Rectangle2D select(List<Rectangle2D> areas, double x, double y, double w, double h, boolean drop) {
        Rectangle2D best = areas.get(0);
        double score = Double.NEGATIVE_INFINITY;
        for (var area : areas) {
            if (!drop && matches(area)) return area;
            double dx = Math.min(x + w, area.getMaxX()) - Math.max(x, area.getMinX());
            double dy = Math.min(y + h, area.getMaxY()) - Math.max(y, area.getMinY());
            double overlap = dx > 0 && dy > 0 ? dx * dy : -Math.hypot(Math.min(dx, 0), Math.min(dy, 0));
            if (overlap > score || overlap == score && matches(area)) {
                best = area;
                score = overlap;
            }
        }
        // 副屏临时断开时保留原来的定位，重新接入后可自动回到原屏。
        if (drop || !assigned) {
            assigned = true;
            originX = best.getMinX();
            originY = best.getMinY();
            horizontal = edge(x, w, best.getMinX(), best.getMaxX());
            vertical = edge(y, h, best.getMinY(), best.getMaxY());
        }
        return best;
    }

    private static int edge(double pos, double size, double min, double max) {
        if (pos <= min + SNAP) return -1;
        if (pos + size >= max - SNAP) return 1;
        return 0;
    }

    static double coordinate(double pos, double size, double min, double max, int edge) {
        if (edge < 0) return min;
        if (edge > 0) return Math.max(min, max - size);
        return Math.max(min, Math.min(pos, max - size));
    }
}
