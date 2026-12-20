package com.zhaojq.widget;

/** 一次扫描生成的不可变快照。id 用于排序和别名，展示名称可以重复。 */
record Device(String id, String name, String type, String link, Integer battery, boolean charging, long readAt, boolean waiting, EarLevels ears, boolean inferred, Double hours, String source) {
    Device(String id, String name, String type, String link, Integer battery, boolean charging, long readAt, boolean waiting, EarLevels ears, boolean inferred) {
        this(id, name, type, link, battery, charging, readAt, waiting, ears, inferred, null, null);
    }

    Device withHours(double value, String source) {
        return new Device(id, name, type, link, battery, charging, readAt, waiting, ears, inferred, value, source);
    }

    Device(String id, String name, String type, String link, Integer battery, boolean charging, long readAt, boolean waiting, EarLevels ears) {
        this(id, name, type, link, battery, charging, readAt, waiting, ears, false);
    }

    Device(String id, String name, String type, String link, Integer battery, boolean charging, long readAt, boolean waiting) {
        this(id, name, type, link, battery, charging, readAt, waiting, null);
    }

    Device withEarHours(Double leftHours, Double rightHours) {
        EarLevels timed = new EarLevels(ears.left(), ears.right(), ears.box(), ears.caseTime(), leftHours, rightHours);
        return new Device(id, name, type, link, battery, charging, readAt, waiting, timed, inferred, hours, source);
    }

    Device withLevels(EarLevels levels, long received) {
        // 两侧都没有可用耳机时，圆环只展示实际报告充电的耳机。单耳使用仍以仓外耳为准。
        if (levels.summary() < 0 && (levels.left() >= 128 || levels.right() >= 128)) {
            int lower = Math.min(levels.left() >= 128 ? levels.left() & 127 : 101,
                    levels.right() >= 128 ? levels.right() & 127 : 101);
            return new Device(id, name, type, link, lower, true, received, false, levels);
        }
        if (levels.summary() < 0) return new Device(id, name, type, link, battery, charging, readAt, waiting, levels);
        return new Device(id, name, type, link, levels.summary(), false, received, false, levels);
    }

    String status() {
        if (waiting) return link + " · 暂无响应，移动鼠标可唤醒";
        return battery == null ? link : link + "   ·   " + battery + "%" + (inferred ? " 疑似充电（电量趋势推断）" : charging ? " 充电中" : "");
    }
}

