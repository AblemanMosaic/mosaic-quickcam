package com.mosaic.quickcam.core;

public final class QuickCamBackupPolicyCheck {
    public static void main(String[] args) {
        for (QuickCamBackupPolicy.Scope scope : QuickCamBackupPolicy.Scope.values()) {
            for (boolean kept : new boolean[]{false, true}) {
                for (boolean published : new boolean[]{false, true}) {
                    if (QuickCamBackupPolicy.eligible(scope, published, kept, true, false) ||
                            QuickCamBackupPolicy.eligible(scope, published, kept, false, true))
                        throw new AssertionError("Locked capture admitted");
                }
            }
        }
        if (!QuickCamBackupPolicy.eligible(QuickCamBackupPolicy.Scope.KEPT,
                true, true, false, false) ||
            QuickCamBackupPolicy.eligible(QuickCamBackupPolicy.Scope.KEPT,
                true, false, false, false) ||
            QuickCamBackupPolicy.eligible(QuickCamBackupPolicy.Scope.OFF,
                true, true, false, false)) throw new AssertionError("Scope policy");
        if (QuickCamBackupPolicy.canMove(QuickCamBackupPolicy.State.PUBLISHED,
                QuickCamBackupPolicy.State.BACKED_UP) ||
            !QuickCamBackupPolicy.canMove(QuickCamBackupPolicy.State.REMOTE_ACCEPTED,
                QuickCamBackupPolicy.State.VERIFIED))
            throw new AssertionError("Unverified backup state admitted");
        if (QuickCamBackupPolicy.retryAllowed(8, true, true, true) ||
            QuickCamBackupPolicy.retryAllowed(0, true, false, true) ||
            !QuickCamBackupPolicy.retryAllowed(7, true, true, true))
            throw new AssertionError("Retry admission");
        long previous = 0;
        for (int attempt = 0; attempt < 20; attempt++) {
            long current = QuickCamBackupPolicy.retryDelayMs(attempt);
            if (current < previous || current > 60L * 60_000)
                throw new AssertionError("Retry bound");
            previous = current;
        }
        System.out.println("QuickCam backup policy checks passed");
    }
}
