package com.mosaic.quickcam.core;

/** Device orientation math shared by JPEG/video metadata and the compact shutter. */
public final class QuickCamOrientation {
    private QuickCamOrientation() { }

    public static int jpegDegrees(int sensorDegrees, int deviceDegrees, boolean front) {
        if (sensorDegrees % 90 != 0 || deviceDegrees % 90 != 0)
            throw new IllegalArgumentException("Orientation must be a quarter turn");
        return Math.floorMod(sensorDegrees + (front ? -deviceDegrees : deviceDegrees), 360);
    }

    public static int iconDegrees(int displayDegrees, int deviceDegrees) {
        if (displayDegrees % 90 != 0 || deviceDegrees % 90 != 0)
            throw new IllegalArgumentException("Orientation must be a quarter turn");
        return Math.floorMod(displayDegrees - deviceDegrees + 180, 360) - 180;
    }
}
