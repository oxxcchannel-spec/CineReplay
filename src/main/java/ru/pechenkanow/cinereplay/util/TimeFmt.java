package ru.pechenkanow.cinereplay.util;

public final class TimeFmt {
    private TimeFmt() {
    }

    /** 1:02:03 или 02:03 */
    public static String format(long ms) {
        if (ms < 0) ms = 0;
        long s = ms / 1000;
        long h = s / 3600;
        long m = (s / 60) % 60;
        long sec = s % 60;
        if (h > 0) return String.format("%d:%02d:%02d", h, m, sec);
        return String.format("%02d:%02d", m, sec);
    }

    /** 02:03.45 */
    public static String formatPrecise(long ms) {
        if (ms < 0) ms = 0;
        return format(ms) + String.format(".%02d", (ms % 1000) / 10);
    }

    public static String size(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format("%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) return String.format("%.1f MB", bytes / 1024.0 / 1024.0);
        return String.format("%.2f GB", bytes / 1024.0 / 1024.0 / 1024.0);
    }
}
