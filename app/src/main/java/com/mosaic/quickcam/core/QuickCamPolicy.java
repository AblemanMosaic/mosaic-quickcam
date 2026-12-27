package com.mosaic.quickcam.core;

/** Deterministic choices shared by the Android UI and the core check. */
public final class QuickCamPolicy {
    private static final int[] BURST_COUNTS = {6, 10, 20, 30};
    private static final int[] MERGED_COUNTS = {3, 7, 10, 20, 30};

    public enum VideoStart { REQUEST_MICROPHONE, WITH_AUDIO, SILENT }

    private QuickCamPolicy() { }

    public static int defaultBurstCount() { return 6; }

    public static int maxBurstCount() { return BURST_COUNTS[BURST_COUNTS.length - 1]; }
    public static int defaultMergedCount() { return MERGED_COUNTS[0]; }

    public static int normalizeMergedCount(int requested) {
        for (int count : MERGED_COUNTS) if (count == requested) return count;
        return defaultMergedCount();
    }

    public static int normalizeBurstCount(int requested) {
        for (int count : BURST_COUNTS) if (count == requested) return count;
        return defaultBurstCount();
    }

    public static int nextBurstCount(int current) {
        int valid = normalizeBurstCount(current);
        for (int i = 0; i < BURST_COUNTS.length; i++) {
            if (BURST_COUNTS[i] == valid) return BURST_COUNTS[(i + 1) % BURST_COUNTS.length];
        }
        throw new IllegalStateException("No burst count available");
    }

    public static int nextCaptureMode(int current) {
        return current >= 0 && current < 4 ? current + 1 : 0;
    }

    public static int normalizeSpacingCode(int code) {
        return code >= 1 && code <= 4 ? code : 2;
    }

    public static int spacingMillis(int code) {
        switch (normalizeSpacingCode(code)) {
            case 1: return 250;
            case 3: return 1000;
            case 4: return 2000;
            default: return 500;
        }
    }

    /** Planned time between the first and last frame; -1 means no finite count was supplied. */
    public static long plannedIntervalSpanMillis(int spacingCode, int frameCount) {
        if (frameCount <= 0) return -1L;
        return ((long) frameCount - 1L) * spacingMillis(spacingCode);
    }

    public static int[] burstSchedule(int count) {
        if (normalizeBurstCount(count) != count) throw new IllegalArgumentException("Unsupported burst count");
        int[] sequence = new int[count];
        for (int i = 0; i < count; i++) sequence[i] = i;
        return sequence;
    }

    public static int[] mergedSchedule(int count) {
        if (normalizeMergedCount(count) != count) throw new IllegalArgumentException("Unsupported merged count");
        int[] sequence = new int[count];
        for (int i = 0; i < count; i++) sequence[i] = i;
        return sequence;
    }

    public static VideoStart videoStart(boolean microphoneGranted, boolean alreadyPrompted) {
        if (microphoneGranted) return VideoStart.WITH_AUDIO;
        return alreadyPrompted ? VideoStart.SILENT : VideoStart.REQUEST_MICROPHONE;
    }

    /** Returns -1 for a duplicate; otherwise the insertion point in ascending media-ID order. */
    public static int reviewInsertionIndex(long[] sortedIds, long incomingId) {
        if (incomingId < 0) throw new IllegalArgumentException("Invalid media ID");
        int index = 0;
        for (long id : sortedIds) {
            if (id == incomingId) return -1;
            if (id > incomingId) break;
            index++;
        }
        return index;
    }
}
