package com.mosaic.quickcam;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.util.LruCache;
import android.util.Size;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.ImageView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Read-only sequence playback in the gallery preview; editing stays in ProjectEditorView. */
final class SequencePreviewView extends FrameLayout {
    private final Activity activity;
    private final ArrayList<Uri> frames;
    private final int frameMs;
    private final ImageView image;
    private final ExecutorService decodes = Executors.newSingleThreadExecutor();
    private final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(20 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) { return value.getByteCount(); }
    };
    private final Set<String> loading = new HashSet<>();
    private int index;
    private boolean playing;
    private boolean closed;
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (closed || !playing || frames.size() < 2) return;
            showFrame((index + 1) % frames.size());
            postDelayed(this, frameMs);
        }
    };

    SequencePreviewView(Activity activity, List<Uri> sourceFrames, int frameMs, Drawable poster) {
        super(activity);
        this.activity = activity;
        this.frames = new ArrayList<>(sourceFrames);
        this.frameMs = Math.max(100, frameMs);
        setBackgroundColor(Color.BLACK);
        setClickable(true);
        image = new ImageView(activity);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setImageDrawable(poster);
        addView(image, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        if (!frames.isEmpty()) showFrame(0);
    }

    private void load(Uri uri) {
        String key = uri.toString();
        if (cache.get(key) != null || !loading.add(key)) return;
        decodes.execute(() -> {
            Bitmap bitmap = null;
            try { bitmap = activity.getContentResolver().loadThumbnail(uri, new Size(960, 960), null); }
            catch (Exception error) { android.util.Log.w("MosaicQuickCam", "Sequence preview unavailable", error); }
            Bitmap result = bitmap;
            activity.runOnUiThread(() -> {
                loading.remove(key);
                if (closed) return;
                if (result != null) cache.put(key, result);
                if (result != null && !frames.isEmpty() && frames.get(index).equals(uri)) {
                    image.setImageBitmap(result);
                }
            });
        });
    }

    private void showFrame(int next) {
        if (frames.isEmpty() || closed) return;
        index = Math.max(0, Math.min(next, frames.size() - 1));
        Uri uri = frames.get(index);
        Bitmap ready = cache.get(uri.toString());
        if (ready != null) image.setImageBitmap(ready);
        else load(uri); // Keep the previous image visible during decode.
        if (frames.size() > 1) load(frames.get((index + 1) % frames.size()));
        if (frames.size() > 2) load(frames.get((index + 2) % frames.size()));
    }

    void play() {
        if (closed || frames.isEmpty()) return;
        playing = true;
        removeCallbacks(tick);
        if (index >= frames.size() - 1) showFrame(0);
        postDelayed(tick, frameMs);
    }

    void stop() {
        playing = false;
        removeCallbacks(tick);
        showFrame(0);
    }

    void close() {
        closed = true;
        playing = false;
        removeCallbacks(tick);
        decodes.shutdownNow();
        cache.evictAll();
    }
}
