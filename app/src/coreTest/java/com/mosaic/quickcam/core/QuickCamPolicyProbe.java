package com.mosaic.quickcam.core;

import java.util.Arrays;

/** CLI parity probe for the Android policy component; never packaged in the APK. */
public final class QuickCamPolicyProbe {
    public static void main(String[] args) {
        if (args.length != 3) throw new IllegalArgumentException("Expected operation, value, flag");
        int operation = Integer.parseInt(args[0]);
        int value = Integer.parseInt(args[1]);
        int flag = Integer.parseInt(args[2]);
        int[] result;
        switch (operation) {
            case 1: result = new int[]{QuickCamPolicy.normalizeBurstCount(value)}; break;
            case 2: result = new int[]{QuickCamPolicy.nextBurstCount(value)}; break;
            case 3:
                QuickCamPolicy.VideoStart choice = QuickCamPolicy.videoStart(value != 0, flag != 0);
                result = new int[]{choice == QuickCamPolicy.VideoStart.REQUEST_MICROPHONE ? 1
                        : choice == QuickCamPolicy.VideoStart.WITH_AUDIO ? 2 : 3};
                break;
            case 4: result = QuickCamPolicy.burstSchedule(value); break;
            case 5: result = new int[]{QuickCamPolicy.nextCaptureMode(value)}; break;
            case 6: result = new int[]{QuickCamPolicy.normalizeSpacingCode(value)}; break;
            case 7: result = new int[]{QuickCamPolicy.normalizeMergedCount(value)}; break;
            case 8: result = QuickCamPolicy.mergedSchedule(value); break;
            default: throw new IllegalArgumentException("Unsupported operation");
        }
        System.out.println(Arrays.toString(result));
    }
}
