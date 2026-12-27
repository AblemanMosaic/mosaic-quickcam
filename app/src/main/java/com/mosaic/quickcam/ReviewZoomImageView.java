package com.mosaic.quickcam;

import android.content.Context;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.ViewConfiguration;
import android.widget.ImageView;

/** Photo review: double tap or pinch to zoom, drag while enlarged, swipe at fit size. */
final class ReviewZoomImageView extends ImageView {
    interface Navigation { void move(int direction); }

    private final Matrix transform = new Matrix();
    private final GestureDetector taps;
    private final ScaleGestureDetector pinch;
    private final Navigation navigation;
    private float zoom = 1f;
    private float downX;
    private float lastX;
    private float lastY;
    private boolean suppressSwipe;
    private final int swipeDistance;

    ReviewZoomImageView(Context context, Navigation navigation) {
        super(context);
        this.navigation = navigation;
        swipeDistance = (int) (48 * getResources().getDisplayMetrics().density + .5f);
        setScaleType(ScaleType.MATRIX);
        setClickable(true);
        taps = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent event) { return true; }
            @Override public boolean onDoubleTap(MotionEvent event) {
                suppressSwipe = true;
                scaleTo(zoom <= 1.05f ? 2f : 1f, event.getX(), event.getY());
                return true;
            }
        });
        pinch = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector detector) {
                suppressSwipe = true;
                scaleTo(Math.max(1f, Math.min(4f, zoom * detector.getScaleFactor())),
                        detector.getFocusX(), detector.getFocusY());
                return true;
            }
            @Override public boolean onScaleBegin(ScaleGestureDetector detector) {
                suppressSwipe = true;
                return true;
            }
        });
    }

    @Override public void setImageDrawable(Drawable drawable) {
        super.setImageDrawable(drawable);
        post(this::fit);
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        post(this::fit);
    }

    private void fit() {
        Drawable drawable = getDrawable();
        if (drawable == null || getWidth() <= 0 || getHeight() <= 0 ||
                drawable.getIntrinsicWidth() <= 0 || drawable.getIntrinsicHeight() <= 0) return;
        float width = drawable.getIntrinsicWidth();
        float height = drawable.getIntrinsicHeight();
        float factor = Math.min(getWidth() / width, getHeight() / height);
        transform.reset();
        transform.postScale(factor, factor);
        transform.postTranslate((getWidth() - width * factor) / 2f,
                (getHeight() - height * factor) / 2f);
        zoom = 1f;
        setImageMatrix(transform);
    }

    private void scaleTo(float target, float x, float y) {
        if (getDrawable() == null) return;
        float ratio = target / zoom;
        transform.postScale(ratio, ratio, x, y);
        zoom = target;
        constrain();
    }

    private void constrain() {
        Drawable drawable = getDrawable();
        if (drawable == null) return;
        RectF bounds = new RectF(0, 0, drawable.getIntrinsicWidth(), drawable.getIntrinsicHeight());
        transform.mapRect(bounds);
        float dx = bounds.width() <= getWidth() ? (getWidth() - bounds.width()) / 2f - bounds.left :
                bounds.left > 0 ? -bounds.left : bounds.right < getWidth() ? getWidth() - bounds.right : 0;
        float dy = bounds.height() <= getHeight() ? (getHeight() - bounds.height()) / 2f - bounds.top :
                bounds.top > 0 ? -bounds.top : bounds.bottom < getHeight() ? getHeight() - bounds.bottom : 0;
        transform.postTranslate(dx, dy);
        setImageMatrix(transform);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            downX = lastX = event.getX();
            lastY = event.getY();
            suppressSwipe = false;
        }
        pinch.onTouchEvent(event);
        taps.onTouchEvent(event);
        if (action == MotionEvent.ACTION_POINTER_DOWN) suppressSwipe = true;
        if (action == MotionEvent.ACTION_MOVE && event.getPointerCount() == 1 && zoom > 1f && !pinch.isInProgress()) {
            float dx = event.getX() - lastX;
            float dy = event.getY() - lastY;
            if (Math.abs(dx) > ViewConfiguration.get(getContext()).getScaledTouchSlop() / 2f ||
                    Math.abs(dy) > ViewConfiguration.get(getContext()).getScaledTouchSlop() / 2f) {
                transform.postTranslate(dx, dy);
                constrain();
                suppressSwipe = true;
            }
        }
        if (action == MotionEvent.ACTION_UP) {
            float dx = event.getX() - downX;
            if (zoom <= 1.01f && !suppressSwipe && Math.abs(dx) > swipeDistance) {
                navigation.move(dx < 0 ? 1 : -1);
            }
            performClick();
        }
        lastX = event.getX();
        lastY = event.getY();
        return true;
    }

    @Override public boolean performClick() { super.performClick(); return true; }
}
