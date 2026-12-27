package com.mosaic.quickcam.core;

import java.util.Arrays;

public final class QuickCamPolicyCheck {
    public static void main(String[] args) {
        require(QuickCamPolicy.normalizeBurstCount(999) == 6, "invalid saved count falls back");
        require(QuickCamPolicy.nextBurstCount(6) == 10, "6 to 10");
        require(QuickCamPolicy.nextBurstCount(10) == 20, "10 to 20");
        require(QuickCamPolicy.nextBurstCount(20) == 30, "20 to 30");
        require(QuickCamPolicy.nextBurstCount(30) == 6, "30 wraps to 6");
        require(QuickCamPolicy.nextCaptureMode(0) == 1, "single to burst");
        require(QuickCamPolicy.nextCaptureMode(1) == 2, "burst to interval");
        require(QuickCamPolicy.nextCaptureMode(2) == 3, "interval to stop motion");
        require(QuickCamPolicy.nextCaptureMode(3) == 4, "stop motion to merged burst");
        require(QuickCamPolicy.nextCaptureMode(4) == 0, "merged burst to single");
        require(QuickCamPolicy.normalizeMergedCount(6) == 3, "invalid merged count falls back");
        require(QuickCamPolicy.normalizeSpacingCode(255) == 2, "invalid spacing falls back");
        require(QuickCamPolicy.spacingMillis(4) == 2000, "spacing code to milliseconds");
        require(QuickCamPolicy.plannedIntervalSpanMillis(2, 4) == 1500, "four frames span three gaps");
        require(QuickCamPolicy.plannedIntervalSpanMillis(4, 1) == 0, "one frame has zero span");
        require(QuickCamPolicy.plannedIntervalSpanMillis(3, 0) == -1, "open-ended span is unknown");
        require(QuickCamPolicy.plannedIntervalSpanMillis(99, 4) == 1500, "span uses effective cadence");
        require(QuickCamPolicy.plannedIntervalSpanMillis(1, 30) == 7250, "selected count span");
        require(QuickCamPolicy.plannedIntervalSpanMillis(4, Integer.MAX_VALUE) == 4294967292000L,
                "large planned span does not overflow");
        for (int count : new int[]{6, 10, 20, 30}) {
            int[] expected = new int[count];
            for (int i = 0; i < count; i++) expected[i] = i;
            require(Arrays.equals(QuickCamPolicy.burstSchedule(count), expected), "schedule " + count);
        }
        for (int count : new int[]{3, 7, 10, 20, 30}) {
            int[] expected = new int[count];
            for (int i = 0; i < count; i++) expected[i] = i;
            require(Arrays.equals(QuickCamPolicy.mergedSchedule(count), expected), "merged schedule " + count);
        }
        boolean refused = false;
        try { QuickCamPolicy.burstSchedule(31); } catch (IllegalArgumentException expected) { refused = true; }
        require(refused, "oversized burst refused");
        require(QuickCamPolicy.videoStart(false, false) == QuickCamPolicy.VideoStart.REQUEST_MICROPHONE,
                "first video requests microphone");
        require(QuickCamPolicy.videoStart(false, true) == QuickCamPolicy.VideoStart.SILENT,
                "declined microphone does not reprompt");
        require(QuickCamPolicy.videoStart(true, true) == QuickCamPolicy.VideoStart.WITH_AUDIO,
                "later grant enables audio");
        require(QuickCamPolicy.reviewInsertionIndex(new long[]{2, 8}, 1) == 0, "older review item first");
        require(QuickCamPolicy.reviewInsertionIndex(new long[]{2, 8}, 5) == 1, "middle review item");
        require(QuickCamPolicy.reviewInsertionIndex(new long[]{2, 8}, 9) == 2, "new review item last");
        require(QuickCamPolicy.reviewInsertionIndex(new long[]{2, 8}, 8) == -1, "duplicate review item skipped");
        require(QuickCamOrientation.jpegDegrees(90, 0, false) == 90, "rear portrait orientation");
        require(QuickCamOrientation.jpegDegrees(90, 90, false) == 180, "rear landscape orientation");
        require(QuickCamOrientation.jpegDegrees(90, 90, true) == 0, "front landscape orientation");
        require(QuickCamOrientation.jpegDegrees(90, 270, false) == 0, "opposite landscape orientation");
        require(QuickCamOrientation.iconDegrees(0, 90) == -90, "upright icon with locked display");
        require(QuickCamOrientation.iconDegrees(90, 90) == 0, "upright icon with rotated display");
        require(QuickCamOrientation.iconDegrees(0, 270) == 90, "upright icon opposite landscape");
        PhotoToolsCheck.main(args);
        QuickCamBackupPolicyCheck.main(args);
        System.out.println("QuickCam core checks passed");
    }

    private static void require(boolean condition, String caseName) {
        if (!condition) throw new AssertionError(caseName);
    }
}
