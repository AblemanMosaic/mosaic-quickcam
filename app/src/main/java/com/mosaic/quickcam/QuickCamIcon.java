package com.mosaic.quickcam;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;

/** Small vector controls; no icon library or bitmap decoding on camera launch. */
final class QuickCamIcon extends Drawable {
    enum Shape { CAMERA, SIX_CAMERAS, VIDEO_CAMERA, RECORD, PLAY, PAUSE, STOP,
        BURST_PROJECT, INTERVAL_PROJECT, STOP_MOTION_PROJECT, MERGED_PROJECT, FOLDER }

    private final Shape shape;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float rotationDegrees;

    QuickCamIcon(Shape shape) { this.shape = shape; }

    float getRotationDegrees() { return rotationDegrees; }

    void setRotationDegrees(float degrees) {
        rotationDegrees = degrees;
        invalidateSelf();
    }

    @Override public void draw(Canvas canvas) {
        int save = canvas.save();
        canvas.translate(getBounds().left, getBounds().top);
        canvas.scale(getBounds().width() / 24f, getBounds().height() / 24f);
        canvas.rotate(rotationDegrees, 12f, 12f);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(shape == Shape.RECORD ? 0xFFFF4747 : Color.WHITE);
        switch (shape) {
            case CAMERA:
                camera(canvas, 2, 3, 20, 18);
                break;
            case SIX_CAMERAS:
                for (int row = 0; row < 2; row++) {
                    for (int col = 0; col < 3; col++) camera(canvas, 1 + col * 8, 3 + row * 10, 7, 8);
                }
                break;
            case VIDEO_CAMERA:
                canvas.drawRoundRect(2, 5, 16, 19, 2, 2, paint);
                Path lens = new Path();
                lens.moveTo(17, 9); lens.lineTo(23, 5); lens.lineTo(23, 19);
                lens.lineTo(17, 15); lens.close();
                canvas.drawPath(lens, paint);
                break;
            case RECORD:
                canvas.drawCircle(12, 12, 8, paint);
                break;
            case PLAY:
                Path triangle = new Path();
                triangle.moveTo(5, 3); triangle.lineTo(21, 12); triangle.lineTo(5, 21); triangle.close();
                canvas.drawPath(triangle, paint);
                break;
            case PAUSE:
                canvas.drawRoundRect(4, 3, 10, 21, 1, 1, paint);
                canvas.drawRoundRect(14, 3, 20, 21, 1, 1, paint);
                break;
            case STOP:
                canvas.drawRoundRect(4, 4, 20, 20, 2, 2, paint);
                break;
            case BURST_PROJECT:
                for (int i = 0; i < 3; i++) camera(canvas, 1 + i * 7, 8, 7, 8);
                break;
            case INTERVAL_PROJECT:
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(2.5f);
                canvas.drawCircle(12, 12, 9, paint);
                canvas.drawLine(12, 12, 12, 6, paint);
                canvas.drawLine(12, 12, 17, 14, paint);
                break;
            case STOP_MOTION_PROJECT:
                canvas.drawRoundRect(3, 3, 21, 21, 2, 2, paint);
                paint.setColor(Color.DKGRAY);
                canvas.drawRoundRect(7, 7, 17, 17, 1, 1, paint);
                paint.setColor(Color.WHITE);
                canvas.drawCircle(5, 6, 1, paint);
                canvas.drawCircle(5, 12, 1, paint);
                canvas.drawCircle(5, 18, 1, paint);
                canvas.drawCircle(19, 6, 1, paint);
                canvas.drawCircle(19, 12, 1, paint);
                canvas.drawCircle(19, 18, 1, paint);
                break;
            case MERGED_PROJECT:
                canvas.drawRoundRect(2, 7, 17, 21, 1, 1, paint);
                paint.setColor(0xFFBBBBBB);
                canvas.drawRoundRect(7, 2, 22, 16, 1, 1, paint);
                break;
            case FOLDER:
                canvas.drawRoundRect(2, 7, 22, 21, 2, 2, paint);
                canvas.drawRoundRect(3, 3, 12, 10, 1, 1, paint);
                break;
        }
        canvas.restoreToCount(save);
    }

    private void camera(Canvas canvas, float x, float y, float w, float h) {
        canvas.drawRoundRect(x, y + h * .2f, x + w, y + h, h * .12f, h * .12f, paint);
        canvas.drawRoundRect(x + w * .2f, y, x + w * .55f, y + h * .35f, h * .08f, h * .08f, paint);
        int color = paint.getColor();
        paint.setColor(Color.DKGRAY);
        canvas.drawCircle(x + w * .52f, y + h * .59f, h * .23f, paint);
        paint.setColor(color);
    }

    @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
    @Override public void setColorFilter(android.graphics.ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    @Override public int getIntrinsicWidth() { return 24; }
    @Override public int getIntrinsicHeight() { return 24; }
}
