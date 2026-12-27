package com.mosaic.quickcam.core;

import java.util.Arrays;

public final class PhotoToolsCheck {
    public static void main(String[] args) {
        PhotoTools.Frame source = new PhotoTools.Frame(4, 2, new int[]{
                0xff010101, 0xff020202, 0xff030303, 0xff040404,
                0xff050505, 0xff060606, 0xff070707, 0xff080808});
        PhotoTools.Frame square = PhotoTools.cropCenter(source, 1, 1);
        require(square.width == 2 && square.height == 2 && square.pixels[0] == 0xff020202 &&
                square.pixels[3] == 0xff070707, "center crop");
        PhotoTools.Frame rotated = PhotoTools.rotateRight(square);
        require(Arrays.equals(rotated.pixels, new int[]{0xff060606, 0xff020202, 0xff070707, 0xff030303}),
                "rotate right");
        PhotoTools.Frame color = new PhotoTools.Frame(1, 1, new int[]{0xff406080});
        require(PhotoTools.applyLook(color, PhotoTools.Look.WARM).pixels[0] == 0xff526074, "warm look");
        require(PhotoTools.applyLook(color, PhotoTools.Look.COOL).pixels[0] == 0xff366092, "cool look");
        int gray = PhotoTools.applyLook(color, PhotoTools.Look.MONO).pixels[0];
        require((gray & 255) == (gray >> 8 & 255) && (gray & 255) == (gray >> 16 & 255), "mono look");
        PhotoTools.Frame black = new PhotoTools.Frame(2, 2, new int[]{0xff000000,0xff000000,0xff000000,0xff000000});
        PhotoTools.Frame white = new PhotoTools.Frame(2, 2, new int[]{0xffffffff,0xffffffff,0xffffffff,0xffffffff});
        require(PhotoTools.merge(Arrays.asList(black, white)).pixels[0] == 0xff7f7f7f, "mean merge");
        PhotoTools.Frame low = new PhotoTools.Frame(1, 1, new int[]{0xff5a5a5a});
        PhotoTools.Frame middle = new PhotoTools.Frame(1, 1, new int[]{0xff646464});
        PhotoTools.Frame high = new PhotoTools.Frame(1, 1, new int[]{0xff6e6e6e});
        require(PhotoTools.merge(Arrays.asList(low, middle, high)).pixels[0] == 0xff646464,
                "three-frame noise averages to center");
        PhotoTools.StackAccumulator stack = new PhotoTools.StackAccumulator(low);
        for (int i = 1; i < 30; i++) stack.add(i % 3 == 0 ? low : i % 3 == 1 ? middle : high);
        require(stack.frameCount() == 30, "thirty frames accumulated");
        require(stack.finish().pixels[0] == 0xff646464, "thirty frames average");
        boolean stackRefused = false;
        try { stack.add(high); } catch (IllegalArgumentException expected) { stackRefused = true; }
        require(stackRefused, "thirty frame limit");
        int[] referencePixels = new int[32 * 32];
        int[] shiftedPixels = new int[32 * 32];
        for (int y = 0; y < 32; y++) for (int x = 0; x < 32; x++) {
            int value = (x * 47 + y * 19 + x * y * 3) & 255;
            referencePixels[y * 32 + x] = 0xff000000 | value << 16 | value << 8 | value;
        }
        for (int y = 1; y < 32; y++) for (int x = 0; x < 31; x++) {
            shiftedPixels[(y - 1) * 32 + x + 1] = referencePixels[y * 32 + x];
        }
        PhotoTools.Frame aligned = PhotoTools.merge(Arrays.asList(
                new PhotoTools.Frame(32, 32, referencePixels), new PhotoTools.Frame(32, 32, shiftedPixels)));
        require(aligned.pixels[16 * 32 + 16] == referencePixels[16 * 32 + 16], "translated frame aligned");
        PhotoTools.StackAccumulator alignedStack = new PhotoTools.StackAccumulator(
                new PhotoTools.Frame(32, 32, referencePixels));
        alignedStack.add(new PhotoTools.Frame(32, 32, shiftedPixels));
        require(alignedStack.finish().pixels[16 * 32 + 16] == referencePixels[16 * 32 + 16],
                "streamed translated frame aligned");
        boolean refused = false;
        try { PhotoTools.merge(Arrays.asList(black)); }
        catch (IllegalArgumentException expected) { refused = true; }
        require(refused, "one frame refused");
        refused = false;
        try { PhotoTools.merge(Arrays.asList(black, new PhotoTools.Frame(1, 1, new int[]{0xff000000}))); }
        catch (IllegalArgumentException expected) { refused = true; }
        require(refused, "different dimensions refused");
        System.out.println("QuickCam photo tools checks passed");
    }

    private static void require(boolean value, String name) {
        if (!value) throw new AssertionError(name);
    }
}
