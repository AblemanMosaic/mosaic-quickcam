package com.mosaic.quickcam.core;

import java.util.List;

/** Bounded, platform-independent pixels for edits and short burst fusion. */
public final class PhotoTools {
    private PhotoTools() { }

    public enum Look { ORIGINAL, MONO, WARM, COOL }

    public static final class Frame {
        public final int width;
        public final int height;
        public final int[] pixels;

        public Frame(int width, int height, int[] pixels) {
            if (width < 1 || height < 1 || (long) width * height > 8_000_000 ||
                    pixels == null || pixels.length != width * height) {
                throw new IllegalArgumentException("Invalid or oversized frame");
            }
            this.width = width;
            this.height = height;
            this.pixels = pixels.clone();
        }
    }

    public static Frame cropCenter(Frame source, int ratioWidth, int ratioHeight) {
        if (ratioWidth < 1 || ratioHeight < 1) throw new IllegalArgumentException("Invalid crop ratio");
        int width = source.width;
        int height = source.height;
        if ((long) width * ratioHeight > (long) height * ratioWidth) width = height * ratioWidth / ratioHeight;
        else height = width * ratioHeight / ratioWidth;
        int left = (source.width - width) / 2;
        int top = (source.height - height) / 2;
        int[] result = new int[width * height];
        for (int y = 0; y < height; y++) {
            System.arraycopy(source.pixels, (top + y) * source.width + left, result, y * width, width);
        }
        return new Frame(width, height, result);
    }

    public static Frame rotateRight(Frame source) {
        int[] result = new int[source.pixels.length];
        for (int y = 0; y < source.height; y++) {
            for (int x = 0; x < source.width; x++) {
                result[x * source.height + (source.height - 1 - y)] = source.pixels[y * source.width + x];
            }
        }
        return new Frame(source.height, source.width, result);
    }

    public static Frame applyLook(Frame source, Look look) {
        if (look == Look.ORIGINAL) return source;
        int[] result = new int[source.pixels.length];
        for (int i = 0; i < result.length; i++) {
            int pixel = source.pixels[i];
            int red = pixel >> 16 & 255;
            int green = pixel >> 8 & 255;
            int blue = pixel & 255;
            if (look == Look.MONO) {
                red = green = blue = (red * 77 + green * 150 + blue * 29) >> 8;
            } else if (look == Look.WARM) {
                red = clamp(red + 18);
                blue = clamp(blue - 12);
            } else {
                red = clamp(red - 10);
                blue = clamp(blue + 18);
            }
            result[i] = 0xff000000 | red << 16 | green << 8 | blue;
        }
        return new Frame(source.width, source.height, result);
    }

    /** Align up to five equal-sized frames by a small translation, then average overlapping pixels. */
    public static Frame merge(List<Frame> frames) {
        if (frames == null || frames.size() < 2 || frames.size() > 5) {
            throw new IllegalArgumentException("Merge needs two to five frames");
        }
        Frame reference = frames.get(0);
        for (Frame frame : frames) {
            if (frame.width != reference.width || frame.height != reference.height) {
                throw new IllegalArgumentException("Frame dimensions differ");
            }
        }
        int count = frames.size();
        int[][] shifts = new int[count][2];
        for (int i = 1; i < count; i++) shifts[i] = bestShift(reference, frames.get(i));
        int[] merged = new int[reference.pixels.length];
        for (int y = 0; y < reference.height; y++) {
            for (int x = 0; x < reference.width; x++) {
                int red = 0, green = 0, blue = 0, samples = 0;
                for (int i = 0; i < count; i++) {
                    int sx = x + shifts[i][0], sy = y + shifts[i][1];
                    if (sx < 0 || sy < 0 || sx >= reference.width || sy >= reference.height) continue;
                    int pixel = frames.get(i).pixels[sy * reference.width + sx];
                    red += pixel >> 16 & 255;
                    green += pixel >> 8 & 255;
                    blue += pixel & 255;
                    samples++;
                }
                merged[y * reference.width + x] = 0xff000000 |
                        (red / samples) << 16 | (green / samples) << 8 | blue / samples;
            }
        }
        return new Frame(reference.width, reference.height, merged);
    }

    /** Accumulates aligned frames without retaining the whole burst in decoded memory. */
    public static final class StackAccumulator {
        private final Frame reference;
        private final int[] reds;
        private final int[] greens;
        private final int[] blues;
        private final byte[] samples;
        private int frameCount;

        public StackAccumulator(Frame first) {
            reference = first;
            int length = first.pixels.length;
            reds = new int[length];
            greens = new int[length];
            blues = new int[length];
            samples = new byte[length];
            add(first);
        }

        public void add(Frame frame) {
            if (frameCount >= 30) throw new IllegalArgumentException("At most thirty frames can be merged");
            if (frame.width != reference.width || frame.height != reference.height) {
                throw new IllegalArgumentException("Frame dimensions differ");
            }
            int[] shift = frameCount == 0 ? new int[]{0, 0} : bestShift(reference, frame);
            for (int y = 0; y < reference.height; y++) {
                for (int x = 0; x < reference.width; x++) {
                    int sx = x + shift[0], sy = y + shift[1];
                    if (sx < 0 || sy < 0 || sx >= reference.width || sy >= reference.height) continue;
                    int pixel = frame.pixels[sy * reference.width + sx];
                    int index = y * reference.width + x;
                    reds[index] += pixel >> 16 & 255;
                    greens[index] += pixel >> 8 & 255;
                    blues[index] += pixel & 255;
                    samples[index]++;
                }
            }
            frameCount++;
        }

        public Frame finish() {
            if (frameCount < 2) throw new IllegalStateException("Merge needs at least two frames");
            int[] merged = new int[reference.pixels.length];
            for (int i = 0; i < merged.length; i++) {
                int count = samples[i] & 255;
                merged[i] = 0xff000000 | (reds[i] / count) << 16 |
                        (greens[i] / count) << 8 | blues[i] / count;
            }
            return new Frame(reference.width, reference.height, merged);
        }

        public int frameCount() { return frameCount; }
    }

    private static int[] bestShift(Frame reference, Frame candidate) {
        int max = Math.min(6, Math.min(reference.width, reference.height) / 8);
        if (max == 0) return new int[]{0, 0};
        long bestScore = Long.MAX_VALUE;
        int[] best = {0, 0};
        int step = Math.max(1, Math.min(reference.width, reference.height) / 80);
        for (int dy = -max; dy <= max; dy++) {
            for (int dx = -max; dx <= max; dx++) {
                long score = 0;
                int samples = 0;
                for (int y = max; y < reference.height - max; y += step) {
                    for (int x = max; x < reference.width - max; x += step) {
                        int a = luminance(reference.pixels[y * reference.width + x]);
                        int b = luminance(candidate.pixels[(y + dy) * reference.width + x + dx]);
                        score += Math.abs(a - b);
                        samples++;
                    }
                }
                if (samples == 0) return new int[]{0, 0};
                score = score * 1024 / samples;
                if (score < bestScore || (score == bestScore && Math.abs(dx) + Math.abs(dy) <
                        Math.abs(best[0]) + Math.abs(best[1]))) {
                    bestScore = score;
                    best[0] = dx;
                    best[1] = dy;
                }
            }
        }
        return best;
    }

    private static int luminance(int pixel) {
        return ((pixel >> 16 & 255) * 77 + (pixel >> 8 & 255) * 150 + (pixel & 255) * 29) >> 8;
    }

    private static int clamp(int value) { return Math.min(255, Math.max(0, value)); }
}
