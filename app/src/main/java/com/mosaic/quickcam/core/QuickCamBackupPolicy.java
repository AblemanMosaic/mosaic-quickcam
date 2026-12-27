package com.mosaic.quickcam.core;

/** Bounded backup admission rules shared with the Android effect adapter. */
public final class QuickCamBackupPolicy {
    public enum Scope { OFF, KEPT, ALL }
    public enum State {
        LOCAL_PENDING, PUBLISHED, ELIGIBLE, QUEUED, TRANSFERRING,
        REMOTE_ACCEPTED, VERIFIED, BACKED_UP, RETRYABLE_FAILURE,
        BLOCKED, SOURCE_MISSING
    }

    private QuickCamBackupPolicy() { }

    public static boolean eligible(Scope scope, boolean published, boolean kept,
            boolean deviceLocked, boolean secureCameraSession) {
        if (!published || deviceLocked || secureCameraSession) return false;
        return scope == Scope.ALL || (scope == Scope.KEPT && kept);
    }

    public static boolean canMove(State from, State to) {
        if (from == to) return true;
        switch (from) {
            case LOCAL_PENDING: return to == State.PUBLISHED || to == State.SOURCE_MISSING;
            case PUBLISHED: return to == State.ELIGIBLE || to == State.SOURCE_MISSING;
            case ELIGIBLE: return to == State.QUEUED || to == State.BLOCKED ||
                    to == State.SOURCE_MISSING;
            case QUEUED: return to == State.TRANSFERRING || to == State.BLOCKED ||
                    to == State.SOURCE_MISSING;
            case TRANSFERRING: return to == State.REMOTE_ACCEPTED ||
                    to == State.RETRYABLE_FAILURE || to == State.SOURCE_MISSING;
            case REMOTE_ACCEPTED: return to == State.VERIFIED ||
                    to == State.RETRYABLE_FAILURE;
            case VERIFIED: return to == State.BACKED_UP || to == State.RETRYABLE_FAILURE;
            case BACKED_UP: return to == State.ELIGIBLE || to == State.SOURCE_MISSING;
            case RETRYABLE_FAILURE: return to == State.QUEUED || to == State.BLOCKED ||
                    to == State.SOURCE_MISSING;
            case BLOCKED: return to == State.ELIGIBLE || to == State.SOURCE_MISSING;
            case SOURCE_MISSING: return to == State.PUBLISHED;
            default: return false;
        }
    }

    public static boolean retryAllowed(int attempt, boolean accountReady,
            boolean networkAllowed, boolean sourceAvailable) {
        return attempt >= 0 && attempt < 8 && accountReady && networkAllowed && sourceAvailable;
    }

    public static long retryDelayMs(int attempt) {
        if (attempt < 0) throw new IllegalArgumentException("Negative retry attempt");
        return Math.min(60L * 60_000, 5_000L << Math.min(attempt, 10));
    }
}
