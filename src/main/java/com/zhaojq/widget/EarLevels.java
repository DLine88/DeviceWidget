package com.zhaojq.widget;

/** 原始值的最高位为充电标志，-1 表示耳机没有报告该位置。 */
record EarLevels(int left, int right, int box, long caseTime, Double leftHours, Double rightHours) {
    EarLevels(int left, int right, int box, long caseTime) {
        this(left, right, box, caseTime, null, null);
    }

    static boolean active(int value) { return value >= 0 && value <= 100; }
    // 充电仓读数和时间仅影响悬浮提示，不重建卡片或重启低电量动画。
    static boolean sameIcons(EarLevels a, EarLevels b) {
        return a == b || a != null && b != null && a.left == b.left && a.right == b.right
                && java.util.Objects.equals(a.leftHours, b.leftHours)
                && java.util.Objects.equals(a.rightHours, b.rightHours);
    }

    EarLevels withCachedCase(EarLevels previous) {
        if (box >= 0 || previous == null || previous.box < 0) return this;
        return new EarLevels(left, right, previous.box, previous.caseTime, leftHours, rightHours);
    }

    boolean dual() { return active(left) && active(right); }
    boolean single() { return active(left) != active(right); }
    int summary() {
        if (dual()) return Math.min(left, right);
        if (single()) return active(left) ? left : right;
        return -1;
    }
    static String describe(int value) {
        if (value < 0) return "—";
        return (value & 127) + "%" + (value >= 128 ? " 充电中" : "");
    }
    String detail() {
        String time = box < 0 ? "" : " · " + java.time.Instant.ofEpochMilli(caseTime)
                .atZone(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss"));
        return "左耳 " + describe(left) + "    右耳 " + describe(right) + "\n充电仓 " + describe(box) + time;
    }
}
