package app.atp.player.androidtv;

import java.util.ArrayList;
import java.util.List;

/**
 * 顶部黑边硬编码跑马灯识别与遮盖策略（完整对齐 Apple TV 端 MarqueeShield.swift）。
 */
final class MarqueeShield {

    enum Mode {
        AUTO("auto", "自动识别并遮盖（推荐）", "自动", -1.0),
        MASK_7("mask_7", "顶部遮罩 · 窄（6.5%）", "窄 6.5%", 0.065),
        MASK_10("mask_10", "顶部遮罩 · 中（10%）", "中 10%", 0.10),
        MASK_14("mask_14", "顶部遮罩 · 宽（13.5%）", "宽 13.5%", 0.135),
        OFF("off", "关闭", "关", 0.0);

        final String key;
        final String menuTitle;
        final String shortLabel;
        final double fixedTopPercent;

        Mode(String key, String menuTitle, String shortLabel, double fixedTopPercent) {
            this.key = key;
            this.menuTitle = menuTitle;
            this.shortLabel = shortLabel;
            this.fixedTopPercent = fixedTopPercent;
        }

        static Mode fromKey(String raw) {
            for (Mode m : values()) {
                if (m.key.equals(raw)) return m;
            }
            return AUTO;
        }

        Mode next() {
            Mode[] all = values();
            return all[(ordinal() + 1) % all.length];
        }
    }

    record Detection(boolean detected, double topPct, double bottomPct,
                     boolean hasBottomBar, boolean sceneTooDark, String reason) {}

    record Action(double topPct) {}

    static Action computeAction(Mode mode, Detection detection) {
        if (mode == null || mode == Mode.OFF) {
            return new Action(0.0);
        }
        if (mode.fixedTopPercent > 0.0) {
            return new Action(mode.fixedTopPercent);
        }
        if (detection != null && detection.detected() && detection.topPct() > 0.0) {
            return new Action(Math.max(0.035, Math.min(0.16, detection.topPct())));
        }
        return new Action(0.0);
    }

    private record RowStat(double darkRatio, double brightRatio, double vividRedRatio,
                           int transitions, double meanLuma) {}

    private MarqueeShield() {}

    private static RowStat rowStats(byte[] rgb, int stride, int width, int y) {
        int base = y * stride;
        int dark = 0, bright = 0, vividRed = 0, lumaSum = 0, transitions = 0;
        int prevState = 0;
        int step = width <= 480 ? 1 : 2;
        int count = 0;

        for (int x = 0; x < width; x += step) {
            int idx = base + x * 3;
            int r = rgb[idx] & 0xFF;
            int g = rgb[idx + 1] & 0xFF;
            int b = rgb[idx + 2] & 0xFF;
            int luma = (77 * r + 150 * g + 29 * b) >> 8;
            lumaSum += luma;
            count++;

            boolean isVividRed = r >= 135 && (r - g) >= 65 && (r - b) >= 55;
            if (isVividRed) vividRed++;
            int state;
            if (luma <= 20 && Math.max(r, Math.max(g, b)) <= 26) {
                dark++;
                state = -1;
            } else if (luma >= 115 || isVividRed) {
                bright++;
                state = 1;
            } else {
                state = 0;
            }
            if (state != 0 && prevState != 0 && state != prevState) {
                transitions++;
            }
            if (state != 0) prevState = state;
        }
        if (count <= 0) return new RowStat(1, 0, 0, 0, 0);
        double d = count;
        return new RowStat(dark / d, bright / d, vividRed / d, transitions, lumaSum / d);
    }

    static Detection detectTopMarqueeRGB(byte[] rgb, int width, int height) {
        return detectTopMarqueeRGB(rgb, width, height, width * 3);
    }

    static Detection detectTopMarqueeRGB(byte[] rgb, int width, int height, int rowStride) {
        if (width < 64 || height < 48) {
            return new Detection(false, 0, 0, false, false, "too_small");
        }
        if (rgb == null || rgb.length < rowStride * height) {
            return new Detection(false, 0, 0, false, false, "short_buffer");
        }

        // 1. 中部正片亮度检查
        int midStart = (int) (height * 0.24);
        int midEnd = (int) (height * 0.76);
        int midStep = Math.max(1, (midEnd - midStart) / 12);
        double midLumaSum = 0, midVisibleSum = 0;
        int midCount = 0;
        for (int y = midStart; y < midEnd; y += midStep) {
            RowStat st = rowStats(rgb, rowStride, width, y);
            midLumaSum += st.meanLuma;
            midVisibleSum += 1.0 - st.darkRatio;
            midCount++;
        }
        double avgMidLuma = midLumaSum / Math.max(1, midCount);
        double avgMidVisible = midVisibleSum / Math.max(1, midCount);
        if (avgMidLuma < 8.5 && avgMidVisible < 0.22) {
            return new Detection(false, 0, 0, false, true, "dark_scene");
        }

        // 2. 扫描底部纯黑边高度（3.2% ~ 17.5%）
        int maxBarRows = Math.max(4, (int) (height * 0.18));
        int bottomBlackRows = 0;
        for (int offset = 0; offset < maxBarRows; offset++) {
            int row = height - 1 - offset;
            RowStat st = rowStats(rgb, rowStride, width, row);
            if (st.darkRatio >= 0.90 && st.brightRatio <= 0.03) {
                bottomBlackRows++;
            } else {
                break;
            }
        }
        double bottomPct = (double) bottomBlackRows / height;
        boolean hasBottomBar = bottomPct >= 0.032 && bottomPct <= 0.175;

        // 3. 逐行扫描顶部 0..19%
        int scanRows = Math.min(height / 4, Math.max(8, (int) (height * 0.19)));
        RowStat[] stats = new RowStat[scanRows];
        for (int y = 0; y < scanRows; y++) {
            stats[y] = rowStats(rgb, rowStride, width, y);
        }

        int minTextRows = Math.max(3, (int) Math.round(height * 0.014));
        List<Integer> textIndices = new ArrayList<>();
        for (int y = 0; y < scanRows; y++) {
            if (isTextOnBlack(stats[y])) textIndices.add(y);
        }
        if (textIndices.size() < minTextRows) {
            return new Detection(false, 0, bottomPct, hasBottomBar, false, "no_marquee_text");
        }

        List<Integer> bandRows = new ArrayList<>();
        bandRows.add(textIndices.get(0));
        for (int i = 1; i < textIndices.size(); i++) {
            int idx = textIndices.get(i);
            if (idx - bandRows.get(bandRows.size() - 1) <= 3) {
                bandRows.add(idx);
            } else {
                break;
            }
        }
        if (bandRows.size() < minTextRows) {
            return new Detection(false, 0, bottomPct, hasBottomBar, false, "thin_text_band");
        }

        int bandTop = bandRows.get(0);
        int bandBottom = bandRows.get(bandRows.size() - 1);
        if ((double) bandBottom / height > 0.165) {
            return new Detection(false, 0, bottomPct, hasBottomBar, false, "text_too_low");
        }

        int quietAbove = 0;
        for (int y = 0; y < bandTop; y++) {
            if (isQuietBlack(stats[y])) quietAbove++;
        }
        int contentStart = bandBottom + 1;
        int quietBelow = 0;
        while (contentStart < scanRows && isQuietBlack(stats[contentStart])) {
            quietBelow++;
            contentStart++;
        }

        int trSum = 0, maxTr = 0;
        boolean hasVividRed = false;
        for (int idx : bandRows) {
            trSum += stats[idx].transitions;
            if (stats[idx].transitions > maxTr) maxTr = stats[idx].transitions;
            if (stats[idx].vividRedRatio >= 0.004) hasVividRed = true;
        }
        double avgTr = (double) trSum / bandRows.size();
        double topPct = (double) contentStart / height;

        // 情况 A：存在对称底黑边
        if (hasBottomBar) {
            int expectedTop = bottomBlackRows;
            if (bandBottom <= expectedTop + Math.max(2, (int) (height * 0.012))
                    && (quietAbove >= 1 || quietBelow >= 1)
                    && (avgTr >= 12 || hasVividRed)) {
                double finalTop = (double) Math.max(contentStart, expectedTop) / height;
                if (finalTop > bottomPct + 0.025) {
                    finalTop = Math.min(bottomPct + 0.006, Math.max(topPct, bottomPct));
                }
                finalTop = Math.max(0.035, Math.min(0.18, finalTop));
                return new Detection(true, finalTop, bottomPct, true, false,
                        "letterbox_marquee(tr=" + Math.round(avgTr) + ",red=" + (hasVividRed ? 1 : 0) + ")");
            }
        }

        // 情况 B：无明显对称底黑边
        if (quietAbove >= 1 && quietBelow >= 1 && topPct >= 0.032 && topPct <= 0.155) {
            int belowEnd = Math.min(height, contentStart + Math.max(6, (int) (height * 0.06)));
            double nonDarkSum = 0;
            int belowCount = 0;
            for (int row = contentStart; row < belowEnd; row++) {
                nonDarkSum += 1.0 - rowStats(rgb, rowStride, width, row).darkRatio;
                belowCount++;
            }
            boolean pictureBelow = (nonDarkSum / Math.max(1, belowCount)) >= 0.25;
            boolean strongText = (avgTr >= 18 && maxTr >= 24) || (hasVividRed && avgTr >= 12);
            if (pictureBelow && strongText) {
                return new Detection(true, Math.max(0.035, Math.min(0.16, topPct)), bottomPct, false, false,
                        "top_strip_marquee(tr=" + Math.round(avgTr) + ",red=" + (hasVividRed ? 1 : 0) + ")");
            }
        }

        return new Detection(false, 0, bottomPct, hasBottomBar, false, "not_marquee");
    }

    private static boolean isQuietBlack(RowStat st) {
        return st.darkRatio >= 0.90 && st.brightRatio <= 0.02 && st.vividRedRatio <= 0.005;
    }

    private static boolean isTextOnBlack(RowStat st) {
        boolean hasInk = st.brightRatio >= 0.012 || st.vividRedRatio >= 0.004;
        boolean notSolidBright = st.brightRatio <= 0.65;
        boolean hasStrokes = st.transitions >= 10 || (st.vividRedRatio >= 0.006 && st.transitions >= 6);
        return st.darkRatio >= 0.32 && hasInk && notSolidBright && hasStrokes;
    }
}
