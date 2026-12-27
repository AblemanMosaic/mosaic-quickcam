package com.mosaic.quickcam;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.util.Size;
import android.util.LruCache;
import android.view.DragEvent;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.VideoView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** One transport and timeline shell for image sequences and saved videos. */
final class ProjectEditorView extends FrameLayout {
    interface Listener {
        void onProjectChanged(String projectId);
        void onResumeStopMotion(String projectId);
        boolean isKept(Uri uri);
        void toggleKeep(Uri uri);
        void onClose();
    }

    private final Activity activity;
    private final QuickCamProjects catalog;
    private final Listener listener;
    private final ExecutorService previewImages = Executors.newSingleThreadExecutor();
    private final ExecutorService thumbnailImages = Executors.newSingleThreadExecutor();
    private final LruCache<String, Bitmap> previewCache = new LruCache<String, Bitmap>(24 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap bitmap) { return bitmap.getByteCount(); }
    };
    private final Set<String> loadingPreview = new HashSet<>();
    private QuickCamProjects.Project project;
    private QuickCamProjects.Project savedProject;
    private Uri videoUri;
    private ImageView preview;
    private VideoView video;
    private LinearLayout timeline;
    private HorizontalScrollView timelineScroll;
    private TextView title;
    private TextView position;
    private SeekBar seek;
    private Button timing;
    private Button keepButton;
    private Button loopButton;
    private int frameIndex;
    private boolean playing;
    private boolean loopOn = true;
    private boolean closed;
    private final Runnable playbackTick = new Runnable() {
        @Override public void run() {
            if (closed || !playing) return;
            if (project != null) {
                if (frameIndex + 1 >= project.frames.size()) {
                    if (!loopOn) { playing = false; return; }
                    showFrame(0);
                } else showFrame(frameIndex + 1);
                postDelayed(this, project.frameMs);
            } else if (video != null) {
                seek.setProgress(video.getCurrentPosition());
                position.setText(formatTime(video.getCurrentPosition()) + " / " + formatTime(video.getDuration()));
                if (video.isPlaying()) postDelayed(this, 180);
                else playing = false;
            }
        }
    };

    ProjectEditorView(Activity activity, QuickCamProjects catalog, String projectId, Uri videoUri,
            Listener listener) {
        super(activity);
        this.activity = activity;
        this.catalog = catalog;
        this.listener = listener;
        this.savedProject = projectId == null ? null : catalog.get(projectId);
        this.project = savedProject == null ? null : copyProject(savedProject);
        this.videoUri = videoUri;
        setBackgroundColor(Color.BLACK);
        setFocusableInTouchMode(true);
        build();
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private static String kindName(String kind) {
        if (QuickCamProjects.BURST.equals(kind)) return "Burst";
        if (QuickCamProjects.INTERVAL.equals(kind)) return "Interval";
        if (QuickCamProjects.ALBUM.equals(kind)) return "Photo Album";
        return "Stop Motion";
    }

    private GradientDrawable face(int color, int outline) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(10));
        if (outline != 0) drawable.setStroke(dp(2), outline);
        return drawable;
    }

    private Button button(String label, String description, LinearLayout row, Runnable action) {
        Button control = new Button(activity);
        control.setAllCaps(false);
        control.setText(label);
        control.setTextSize(12);
        control.setTextColor(Color.WHITE);
        control.setContentDescription(description);
        control.setPadding(dp(3), 0, dp(3), 0);
        control.setBackground(face(0xFF35373C, 0xFF666A70));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(48), 1);
        params.setMargins(dp(3), dp(3), dp(3), dp(3));
        row.addView(control, params);
        control.setOnClickListener(v -> action.run());
        return control;
    }

    private void build() {
        LinearLayout column = new LinearLayout(activity);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(6), dp(8), dp(6), dp(8));
        addView(column, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout header = new LinearLayout(activity);
        header.setGravity(Gravity.CENTER_VERTICAL);
        column.addView(header);
        button("Close", "Close project editor", header, () -> requestLeave(listener::onClose));
        title = new TextView(activity);
        title.setTextColor(Color.WHITE);
        title.setTextSize(18);
        title.setGravity(Gravity.CENTER);
        header.addView(title, new LinearLayout.LayoutParams(0, dp(54), 3));
        if (project != null && QuickCamProjects.STOP_MOTION.equals(project.kind)) {
            button("Resume", "Resume capturing this Stop Motion project", header,
                    () -> requestLeave(() -> listener.onResumeStopMotion(project.id)));
        } else {
            TextView spacer = new TextView(activity);
            header.addView(spacer, new LinearLayout.LayoutParams(0, dp(48), 1));
        }

        FrameLayout screen = new FrameLayout(activity);
        column.addView(screen, new LinearLayout.LayoutParams(-1, 0, 1));
        if (project != null) {
            preview = new ImageView(activity);
            preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
            screen.addView(preview, new FrameLayout.LayoutParams(-1, -1));
        } else {
            video = new VideoView(activity);
            screen.addView(video, new FrameLayout.LayoutParams(-1, -1));
            video.setVideoURI(videoUri);
            video.setOnPreparedListener(player -> {
                seek.setMax(Math.max(1, video.getDuration()));
                position.setText("0:00 / " + formatTime(video.getDuration()));
                video.seekTo(1);
            });
            video.setOnCompletionListener(player -> {
                removeCallbacks(playbackTick);
                if (playing && loopOn) {
                    video.seekTo(0);
                    seek.setProgress(0);
                    position.setText("0:00 / " + formatTime(video.getDuration()));
                    video.start();
                    postDelayed(playbackTick, 180);
                } else {
                    playing = false;
                    seek.setProgress(video.getDuration());
                }
            });
            video.setOnErrorListener((player, what, extra) -> {
                position.setText("Video unavailable");
                return true;
            });
        }

        position = new TextView(activity);
        position.setGravity(Gravity.CENTER);
        position.setTextColor(0xFFE6E6E6);
        position.setTextSize(13);
        column.addView(position, new LinearLayout.LayoutParams(-1, dp(28)));
        seek = new SeekBar(activity);
        column.addView(seek, new LinearLayout.LayoutParams(-1, dp(40)));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (!fromUser) return;
                pause();
                if (project != null) showFrame(progress);
                else if (video != null) { video.seekTo(progress); position.setText(formatTime(progress) + " / " + formatTime(video.getDuration())); }
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { pause(); }
            @Override public void onStopTrackingTouch(SeekBar bar) { }
        });

        LinearLayout transport = new LinearLayout(activity);
        column.addView(transport);
        button("|◀", "Previous frame or five seconds", transport, () -> step(-1));
        loopButton = button("Loop On", "Turn playback loop off", transport, this::toggleLoop);
        button("▶", "Play", transport, this::play);
        button("Ⅱ", "Pause", transport, this::pause);
        button("▶|", "Next frame or five seconds", transport, () -> step(1));

        Uri keepUri = project == null ? videoUri : QuickCamProjects.projectUri(project.id);
        LinearLayout keepRow = new LinearLayout(activity);
        column.addView(keepRow);
        keepButton = button(listener.isKept(keepUri) ? "Remove Keep" : "Mark as Keep",
                "Toggle Keep for this item", keepRow, () -> {
                    listener.toggleKeep(keepUri);
                    if (!closed) keepButton.setText(listener.isKept(keepUri) ? "Remove Keep" : "Mark as Keep");
                });

        if (project != null) {
            LinearLayout options = new LinearLayout(activity);
            column.addView(options);
            timing = button((QuickCamProjects.ALBUM.equals(project.kind) ? "Slide " : "Frame ") +
                    project.frameMs + " ms", "Set playback duration per frame", options,
                    this::showTimingMenu);
            TextView hint = new TextView(activity);
            hint.setText("Tap frame • drag to reorder • hold for options");
            hint.setTextColor(0xFFCCCCCC);
            hint.setTextSize(11);
            hint.setGravity(Gravity.CENTER);
            options.addView(hint, new LinearLayout.LayoutParams(0, dp(48), 2));
            timelineScroll = new HorizontalScrollView(activity);
            timelineScroll.setHorizontalScrollBarEnabled(true);
            column.addView(timelineScroll, new LinearLayout.LayoutParams(-1, dp(104)));
            timeline = new LinearLayout(activity);
            timeline.setGravity(Gravity.CENTER_VERTICAL);
            timelineScroll.addView(timeline);
            renderTimeline();
            showFrame(0);
        } else {
            title.setText("Video");
            position.setText("0:00");
        }
    }

    private void showTimingMenu() {
        PopupMenu menu = new PopupMenu(activity, timing);
        for (int millis : new int[]{100, 200, 250, 500, 1000, 2000}) {
            menu.getMenu().add(millis + " ms per frame").setOnMenuItemClickListener(item -> {
                try {
                    project = new QuickCamProjects.Project(project.id, project.kind, project.title,
                            project.createdMs, millis, new ArrayList<>(project.frames));
                    timing.setText((QuickCamProjects.ALBUM.equals(project.kind) ? "Slide " : "Frame ") +
                            project.frameMs + " ms");
                } catch (Exception error) { position.setText("Could not save timing"); }
                return true;
            });
        }
        menu.show();
    }

    private void renderTimeline() {
        if (project == null || timeline == null) return;
        title.setText((QuickCamProjects.ALBUM.equals(project.kind) ? project.title : kindName(project.kind)) +
                " • " + project.frames.size() + (QuickCamProjects.ALBUM.equals(project.kind) ? " photos" : " frames"));
        seek.setMax(Math.max(0, project.frames.size() - 1));
        timeline.removeAllViews();
        for (int i = 0; i < project.frames.size(); i++) {
            final int frame = i;
            Uri uri = project.frames.get(i);
            FrameLayout tile = new FrameLayout(activity);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(82), dp(82));
            params.setMargins(dp(4), dp(4), dp(4), dp(4));
            timeline.addView(tile, params);
            tile.setBackground(face(0xFF242424, i == frameIndex ? 0xFFFFC107 : 0xFF777777));
            ImageView thumb = new ImageView(activity);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            FrameLayout.LayoutParams imageParams = new FrameLayout.LayoutParams(-1, -1);
            imageParams.setMargins(dp(3), dp(3), dp(3), dp(3));
            tile.addView(thumb, imageParams);
            TextView number = new TextView(activity);
            number.setText(Integer.toString(i + 1));
            number.setTextColor(Color.WHITE);
            number.setBackgroundColor(0xAA000000);
            number.setTextSize(11);
            number.setPadding(dp(3), 0, dp(3), 0);
            tile.addView(number, new FrameLayout.LayoutParams(-2, -2, Gravity.START | Gravity.TOP));
            tile.setContentDescription("Frame " + (i + 1) + " of " + project.frames.size() + ". Tap to select, drag to reorder, hold for options");
            loadImage(uri, 180, bitmap -> { if (!closed && thumb.getParent() == tile) thumb.setImageBitmap(bitmap); });
            installFrameTouch(tile, frame);
            tile.setOnDragListener((view, event) -> {
                if (event.getAction() == DragEvent.ACTION_DRAG_ENTERED) {
                    tile.setBackground(face(0xFF38434B, 0xFF67D5FF));
                    return true;
                }
                if (event.getAction() == DragEvent.ACTION_DRAG_EXITED || event.getAction() == DragEvent.ACTION_DRAG_ENDED) {
                    tile.setBackground(face(0xFF242424, frame == frameIndex ? 0xFFFFC107 : 0xFF777777));
                    return true;
                }
                if (event.getAction() == DragEvent.ACTION_DRAG_LOCATION) {
                    if (timelineScroll != null) {
                        int screenX = (int) (tile.getX() + event.getX() - timelineScroll.getScrollX());
                        if (screenX > timelineScroll.getWidth() - dp(42)) timelineScroll.smoothScrollBy(dp(24), 0);
                        else if (screenX < dp(42)) timelineScroll.smoothScrollBy(-dp(24), 0);
                    }
                    return true;
                }
                if (event.getAction() == DragEvent.ACTION_DROP) {
                    Object origin = event.getLocalState();
                    if (origin instanceof Integer) changeOrder((Integer) origin, frame);
                    return true;
                }
                return true;
            });
        }
    }

    private void installFrameTouch(FrameLayout tile, int index) {
        tile.setOnTouchListener(new OnTouchListener() {
            private float downX, downY;
            private boolean dragging, menu;
            private Runnable hold;
            @Override public boolean onTouch(View view, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = event.getRawX(); downY = event.getRawY();
                        dragging = false; menu = false;
                        hold = () -> { menu = true; showFrameMenu(tile, index); };
                        tile.postDelayed(hold, ViewConfiguration.getLongPressTimeout());
                        tile.getParent().requestDisallowInterceptTouchEvent(true);
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (!dragging && !menu && (Math.abs(event.getRawX() - downX) > dp(18) ||
                                Math.abs(event.getRawY() - downY) > dp(18))) {
                            tile.removeCallbacks(hold);
                            dragging = tile.startDragAndDrop(ClipData.newPlainText("frame", Integer.toString(index)),
                                    new View.DragShadowBuilder(tile), index, 0);
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        tile.removeCallbacks(hold);
                        if (!dragging && !menu) { pause(); showFrame(index); }
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        tile.removeCallbacks(hold);
                        return true;
                    default: return true;
                }
            }
        });
    }

    private void showFrameMenu(View anchor, int index) {
        if (project == null || index >= project.frames.size()) return;
        PopupMenu menu = new PopupMenu(activity, anchor);
        menu.getMenu().add("Duplicate in timeline").setOnMenuItemClickListener(item -> {
            try {
                ArrayList<Uri> frames = new ArrayList<>(project.frames);
                frames.add(index + 1, frames.get(index));
                replaceDraft(frames);
                projectChanged(index + 1);
            }
            catch (Exception error) { position.setText("Could not duplicate frame"); }
            return true;
        });
        menu.getMenu().add("Remove from project").setOnMenuItemClickListener(item -> {
            try {
                if (project.frames.size() == 1) { position.setText("Keep at least one frame"); return true; }
                ArrayList<Uri> frames = new ArrayList<>(project.frames);
                frames.remove(index);
                replaceDraft(frames);
                projectChanged(Math.max(0, index - 1));
            }
            catch (Exception error) { position.setText("Could not remove frame"); }
            return true;
        });
        menu.getMenu().add("Delete original file…").setOnMenuItemClickListener(item -> {
            Uri frame = project.frames.get(index);
            new AlertDialog.Builder(activity).setTitle("Delete original photo?")
                    .setMessage("This deletes the photo from Android storage and every copy of it in this project.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Delete", (dialog, which) -> {
                        try {
                            if (activity.getContentResolver().delete(frame, null, null) == 1) {
                                String id = project.id;
                                savedProject = catalog.removeUri(id, frame);
                                ArrayList<Uri> frames = new ArrayList<>(project.frames);
                                frames.removeIf(frame::equals);
                                listener.onProjectChanged(savedProject == null ? null : id);
                                if (savedProject == null || frames.isEmpty()) {
                                    listener.onClose();
                                } else {
                                    replaceDraft(frames);
                                    projectChanged(Math.max(0, index - 1));
                                }
                            } else position.setText("Photo could not be deleted");
                        } catch (Exception error) { position.setText("Photo could not be deleted"); }
                    }).show();
            return true;
        });
        menu.getMenu().add("Frame details").setOnMenuItemClickListener(item -> {
            new AlertDialog.Builder(activity).setTitle("Frame " + (index + 1))
                    .setMessage(project.frames.get(index).toString()).setPositiveButton("Close", null).show();
            return true;
        });
        menu.show();
    }

    private void changeOrder(int from, int to) {
        if (project == null || from == to) return;
        try {
            ArrayList<Uri> frames = new ArrayList<>(project.frames);
            Uri moved = frames.remove(from);
            frames.add(to, moved);
            replaceDraft(frames);
            projectChanged(to);
        }
        catch (Exception error) { position.setText("Could not reorder frames"); }
    }

    private void projectChanged(int select) {
        pause();
        if (project == null || project.frames.isEmpty()) return;
        frameIndex = Math.max(0, Math.min(select, project.frames.size() - 1));
        renderTimeline();
        showFrame(frameIndex);
    }

    private static QuickCamProjects.Project copyProject(QuickCamProjects.Project value) {
        return new QuickCamProjects.Project(value.id, value.kind, value.title, value.createdMs,
                value.frameMs, new ArrayList<>(value.frames));
    }

    private void replaceDraft(ArrayList<Uri> frames) {
        project = new QuickCamProjects.Project(project.id, project.kind, project.title,
                project.createdMs, project.frameMs, frames);
    }

    private boolean hasUnsavedChanges() {
        return project != null && savedProject != null &&
                (project.frameMs != savedProject.frameMs || !project.frames.equals(savedProject.frames));
    }

    void requestLeave(Runnable leave) {
        if (closed) return;
        pause();
        if (!hasUnsavedChanges()) { leave.run(); return; }
        new AlertDialog.Builder(activity).setTitle("Save project changes?")
                .setMessage("Save changes to the frame order, frames, and timing before leaving?")
                .setPositiveButton("Save", (dialog, which) -> {
                    try {
                        catalog.saveDraft(project.id, project.frames, project.frameMs);
                        savedProject = copyProject(project);
                        listener.onProjectChanged(project.id);
                        leave.run();
                    } catch (Exception error) { position.setText("Could not save project"); }
                })
                .setNeutralButton("Discard", (dialog, which) -> leave.run())
                .setNegativeButton("Cancel", null).show();
    }

    private interface BitmapReady { void loaded(Bitmap bitmap); }

    private void loadImage(Uri uri, int size, BitmapReady ready) {
        thumbnailImages.execute(() -> {
            Bitmap bitmap = null;
            try { bitmap = activity.getContentResolver().loadThumbnail(uri, new Size(size, size), null); }
            catch (Exception error) { android.util.Log.w("MosaicQuickCam", "Project frame unavailable", error); }
            Bitmap result = bitmap;
            if (!closed) activity.runOnUiThread(() -> { if (!closed) ready.loaded(result); });
        });
    }

    private void requestPreview(Uri uri) {
        String key = uri.toString();
        if (previewCache.get(key) != null) return;
        synchronized (loadingPreview) { if (!loadingPreview.add(key)) return; }
        previewImages.execute(() -> {
            Bitmap bitmap = null;
            try { bitmap = activity.getContentResolver().loadThumbnail(uri, new Size(960, 960), null); }
            catch (Exception error) { android.util.Log.w("MosaicQuickCam", "Project preview frame unavailable", error); }
            if (bitmap != null) previewCache.put(key, bitmap);
            synchronized (loadingPreview) { loadingPreview.remove(key); }
            Bitmap result = bitmap;
            if (!closed) activity.runOnUiThread(() -> {
                if (closed || project == null || project.frames.isEmpty()) return;
                if (project.frames.get(frameIndex).equals(uri)) {
                    if (result != null) preview.setImageBitmap(result);
                    else position.setText("Frame unavailable");
                }
            });
        });
    }

    private void showFrame(int index) {
        if (project == null || project.frames.isEmpty() || preview == null) return;
        frameIndex = Math.max(0, Math.min(index, project.frames.size() - 1));
        Uri uri = project.frames.get(frameIndex);
        Bitmap ready = previewCache.get(uri.toString());
        if (ready != null) preview.setImageBitmap(ready);
        else requestPreview(uri); // Keep the previous frame visible until this one is ready.
        if (frameIndex + 1 < project.frames.size()) requestPreview(project.frames.get(frameIndex + 1));
        if (frameIndex + 2 < project.frames.size()) requestPreview(project.frames.get(frameIndex + 2));
        if (position != null) position.setText((QuickCamProjects.ALBUM.equals(project.kind) ? "Photo " : "Frame ") +
                (frameIndex + 1) + " / " + project.frames.size());
        if (seek != null) seek.setProgress(frameIndex);
        if (timeline != null) for (int i = 0; i < timeline.getChildCount(); i++) {
            timeline.getChildAt(i).setBackground(face(0xFF242424, i == frameIndex ? 0xFFFFC107 : 0xFF777777));
        }
    }

    private void play() {
        if (project != null) {
            if (project.frames.isEmpty()) return;
            if (frameIndex == project.frames.size() - 1) showFrame(0);
            playing = true;
            removeCallbacks(playbackTick);
            postDelayed(playbackTick, project.frameMs);
        } else if (video != null) {
            if (video.getCurrentPosition() >= video.getDuration() - 50) video.seekTo(0);
            video.start();
            playing = true;
            removeCallbacks(playbackTick);
            postDelayed(playbackTick, 180);
        }
    }

    private void pause() {
        playing = false;
        removeCallbacks(playbackTick);
        if (video != null && video.isPlaying()) video.pause();
    }

    private void toggleLoop() {
        loopOn = !loopOn;
        loopButton.setText(loopOn ? "Loop On" : "Loop Off");
        loopButton.setContentDescription(loopOn ? "Turn playback loop off" : "Turn playback loop on");
    }

    private void step(int direction) {
        pause();
        if (project != null) showFrame(frameIndex + direction);
        else if (video != null) {
            int target = Math.max(0, Math.min(video.getDuration(), video.getCurrentPosition() + direction * 5000));
            video.seekTo(target);
            seek.setProgress(target);
            position.setText(formatTime(target) + " / " + formatTime(video.getDuration()));
        }
    }

    private static String formatTime(int millis) {
        int seconds = Math.max(0, millis) / 1000;
        return (seconds / 60) + ":" + String.format(java.util.Locale.US, "%02d", seconds % 60);
    }

    void close() {
        closed = true;
        pause();
        if (video != null) video.stopPlayback();
        previewImages.shutdownNow();
        thumbnailImages.shutdownNow();
    }
}
