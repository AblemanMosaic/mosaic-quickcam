package com.mosaic.quickcam;

import com.mosaic.quickcam.core.QuickCamPolicy;
import com.mosaic.quickcam.core.PhotoTools;
import com.mosaic.quickcam.core.QuickCamOrientation;

import android.animation.ValueAnimator;
import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ContentValues;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.hardware.camera2.params.MeteringRectangle;
import android.hardware.SensorManager;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaRecorder;
import android.media.AudioManager;
import android.media.MediaMetadataRetriever;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.os.StatFs;
import android.provider.MediaStore;
import android.database.Cursor;
import android.util.LruCache;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.MotionEvent;
import android.view.DragEvent;
import android.view.OrientationEventListener;
import android.view.ViewConfiguration;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.VideoView;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.HashSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** One activity, platform camera APIs, and no background camera service. */
public final class QuickCamActivity extends Activity {
    private static final String LOG_TAG = "MosaicQuickCam";
    private static final int CAMERA_PERMISSION = 10;
    private static final int AUDIO_PERMISSION = 11;
    private static final int CREATE_BACKUP_DOCUMENT = 12;
    private static final int OPEN_BACKUP_DOCUMENT = 13;
    private static final int SELECT_BACKUP_FOLDER = 14;
    private static final String ALBUM = Environment.DIRECTORY_DCIM + "/Mosaic QuickCam";
    private static final String[] FILTER_NAMES = {"All", "Photo", "Video", "Single Shot",
            "Burst", "Interval", "Stop Motion", "Merged Burst", "Albums"};

    private static final class MediaEntry {
        final Uri uri;
        final long takenMs;
        final boolean video;
        final String projectId;
        String modeKind;
        Uri coverUri;
        boolean currentSession;
        MediaEntry(Uri uri, long takenMs, boolean video, boolean currentSession) {
            this(uri, takenMs, video, currentSession, null, video ? "VIDEO" : QuickCamProjects.UNCLASSIFIED, uri);
        }
        MediaEntry(Uri uri, long takenMs, boolean video, boolean currentSession,
                String projectId, String modeKind, Uri coverUri) {
            this.uri = uri;
            this.takenMs = takenMs;
            this.video = video;
            this.currentSession = currentSession;
            this.projectId = projectId;
            this.modeKind = modeKind;
            this.coverUri = coverUri;
        }
    }

    private final ExecutorService saves = Executors.newSingleThreadExecutor();
    private final ExecutorService reviewLoads = Executors.newSingleThreadExecutor();
    private final ExecutorService backupWorker = Executors.newSingleThreadExecutor();
    private final ExecutorService liveFinalizeWorker = Executors.newSingleThreadExecutor();
    private final ExecutorService liveUploadWorker = Executors.newSingleThreadExecutor();
    private static final java.util.concurrent.atomic.AtomicBoolean liveRecoveryStarted =
            new java.util.concurrent.atomic.AtomicBoolean();
    private volatile boolean backupBusy;
    private QuickCamBackupLedger backupLedger;
    private final LruCache<String, Bitmap> thumbnails = new LruCache<String, Bitmap>(8 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap bitmap) { return bitmap.getByteCount(); }
    };
    private final ExecutorService fullReviewLoads = Executors.newSingleThreadExecutor();
    private final AtomicInteger pendingSaves = new AtomicInteger();
    private final ArrayList<MediaEntry> mediaEntries = new ArrayList<>();
    private final ArrayList<FrameLayout> shotTiles = new ArrayList<>();
    private final Map<String, ArrayList<ImageView>> thumbnailRequests = new HashMap<>();
    private final Set<String> sessionProjectIds = new HashSet<>();
    private QuickCamProjects projects;
    private ProjectEditorView projectEditor;

    private CameraManager manager;
    private HandlerThread cameraThread;
    private Handler cameraHandler;
    private TextureView preview;
    private ImageView ghostImage;
    private FrameLayout hud;
    private boolean hudControlsBuilt;
    private Button hudPhotoButton;
    private Button hudVideoButton;
    private Button hudIntervalButton;
    private Button hudCountButton;
    private Button hudMotionButton;
    private Button hudNewProjectButton;
    private Button hudOpacityButton;
    private Button hudCloseButton;
    private Button hudGridButton;
    private Runnable previewHold;
    private boolean previewLongPressed;
    private boolean previewMoved;
    private float previewDownX;
    private float previewDownY;
    private float previewDownRawY;
    private FrameLayout editor;
    private ImageView editorImage;
    private Bitmap editorSource;
    private int editorSerial;
    private int editorCrop;
    private int editorTurns;
    private PhotoTools.Look editorLook = PhotoTools.Look.ORIGINAL;
    private final ArrayList<Uri> stopMotionUris = new ArrayList<>();
    private int ghostRevision;
    private float ghostOpacity = 0.28f;
    private float lastNonzeroGhostOpacity = 0.28f;
    private TextView status;
    private TextView remainingCapacity;
    private LinearLayout.LayoutParams statusLayout;
    private int statusSerial;
    private volatile float jpegBytesPerPixel;
    private final Runnable capacityTick = new Runnable() {
        @Override public void run() {
            if (!active || destroyed || remainingCapacity == null) return;
            updateCapacityEstimate();
            remainingCapacity.postDelayed(this, 10_000);
        }
    };
    private LinearLayout shotStrip;
    private HorizontalScrollView shotScroll;
    private Button scopeButton;
    private Button filterButton;
    private int scopeMode; // 0 Now, 1 Gallery, 2 Kept
    private int mediaFilter; // All, Photo, Video, Single, Burst, Interval, Stop Motion, Merged, Albums
    private boolean galleryLoaded;
    private boolean galleryLoading;
    private boolean galleryBatchUpdating;
    private long galleryScopeStartedNs;
    private int galleryReadyRevision;
    private boolean galleryReadyArmed;
    private boolean galleryReadyReported;
    private FrameLayout root;
    private LinearLayout cameraBottom;
    private LinearLayout actionRow;
    private FrameLayout compactPanel;
    private Button compactMain;
    private Button compactStop;
    private PopupWindow compactChoice;
    private boolean compactHoldTriggered;
    private float compactDownY;
    private FrameLayout expandedPanel;
    private FrameLayout expandedPages;
    private LinearLayout expandedItems;
    private final ScrollView[] expandedScrolls = new ScrollView[FILTER_NAMES.length];
    private final LinearLayout[] expandedItemPages = new LinearLayout[FILTER_NAMES.length];
    private final boolean[] expandedHasMediaPages = new boolean[FILTER_NAMES.length];
    private final boolean[] expandedDirtyPages = new boolean[FILTER_NAMES.length];
    private final boolean[] expandedThumbnailRequestQueued = new boolean[FILTER_NAMES.length];
    private int expandedPagesScope = -1;
    private boolean expandedPrebuildQueued;
    private Button expandedScope;
    private Button expandedFilter;
    private int galleryPosition = 1; // 0 camera, 1 strip, 2 expanded gallery
    private long expandedOpenedNs;
    private int expandedReadyRevision;
    private boolean expandedReadyArmed;
    private boolean expandedReadyReported;
    private float galleryDragY;
    private OrientationEventListener orientationListener;
    private volatile int deviceOrientationDegrees = OrientationEventListener.ORIENTATION_UNKNOWN;
    private Button switchButton;
    private Button photoButton;
    private QuickCamIcon photoGlyph;
    private ValueAnimator photoGlyphAnimator;
    private Button modeButton;
    private Button videoButton;
    private Button pauseButton;
    private PopupWindow burstChoices;
    private int burstChoiceIndex = -1;
    private int[] displayedCounts;
    private boolean longPressTriggered;
    private View review;
    private FrameLayout reviewMediaLayer;
    private View reviewMediaView;
    private LinearLayout reviewControls;
    private VideoView reviewVideo;
    private ImageView reviewVideoPoster;
    private SequencePreviewView reviewSequence;
    private View outgoingReview;
    private VideoView outgoingReviewVideo;
    private SequencePreviewView outgoingReviewSequence;
    private boolean reviewTransitioning;
    private int reviewPosition = -1;
    private Uri reviewUri;

    // Camera state is accessed only on cameraHandler's thread.
    private CameraDevice camera;
    private CameraCaptureSession session;
    private ImageReader imageReader;
    private Surface previewSurface;
    private MediaRecorder recorder;
    private QuickCamLiveSegments liveSession;
    private Uri liveTree;
    private int liveUsedIndex;
    private int liveOrientation;
    private boolean liveNextPrepared;
    private ParcelFileDescriptor videoFile;
    private Uri videoUri;
    private String rearId;
    private String frontId;
    private String cameraId;
    private android.util.Size previewSize;
    private volatile android.util.Size photoSize;
    private android.util.Size videoSize;
    private int sensorOrientation;
    private MeteringRectangle focusRegion;
    private int cameraGeneration;
    private boolean recording;
    private boolean recordingPaused;
    private boolean volumeShutterPress;
    private boolean preparingVideo;
    private boolean burstInFlight;
    private boolean mergedBurstInFlight;
    private String burstProjectId;
    private String intervalProjectId;
    private volatile String activeStopMotionId;
    private String singleProjectId;
    private final ArrayList<byte[]> mergedBurstJpegs = new ArrayList<>();
    private boolean burstSequenceDone;
    private int burstExpected;
    private int burstReceived;
    private boolean singleInFlight;
    private int singleTicket;
    private int singleCaptureMode;
    private int intervalRemaining;
    private int intervalTicket;

    private volatile boolean active;
    private volatile boolean destroyed;
    private volatile boolean firstPreviewPending;
    private boolean fullyDrawnReported;
    private long activityStartedNs;
    private long cameraOpenStartedNs;
    private long singleStartedNs;
    private long burstStartedNs;
    private long videoStartedNs;
    private volatile boolean useFront;
    private boolean secureLaunch;
    private final Runnable secureUnlockCheck = new Runnable() {
        @Override public void run() {
            if (!active || destroyed || !secureLaunch || root == null) return;
            promoteSecureGalleryIfUnlocked();
            if (secureLaunch) root.postDelayed(this, 700);
        }
    };
    private int burstLength;
    private int mergedLength;
    private volatile int captureMode; // 0 Single, 1 Burst, 2 Interval, 3 Stop Motion, 4 Merged Burst
    private int intervalCode;
    private volatile int intervalMs;
    private volatile int photoMegapixels;
    private volatile int videoHeight;
    private boolean gridOn;
    private View gridView;
    private boolean microphonePromptSeen;

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        activityStartedNs = SystemClock.elapsedRealtimeNanos();
        long setupStartedNs = activityStartedNs;
        secureLaunch = MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE.equals(getIntent().getAction());
        if (secureLaunch) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        }
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        manager = (CameraManager) getSystemService(Context.CAMERA_SERVICE);
        burstLength = QuickCamPolicy.normalizeBurstCount(getPreferences(0).getInt("burst_length", QuickCamPolicy.defaultBurstCount()));
        mergedLength = QuickCamPolicy.normalizeMergedCount(getPreferences(0).getInt("merged_length", QuickCamPolicy.defaultMergedCount()));
        intervalCode = QuickCamPolicy.normalizeSpacingCode(getPreferences(0).getInt("interval_code", 2));
        intervalMs = QuickCamPolicy.spacingMillis(intervalCode);
        photoMegapixels = getPreferences(0).getInt("photo_mp", 12);
        videoHeight = getPreferences(0).getInt("video_height", 1080);
        jpegBytesPerPixel = getPreferences(0).getFloat("jpeg_bytes_per_pixel", 0f);
        microphonePromptSeen = getPreferences(0).getBoolean("microphone_prompt_seen", false);
        ghostOpacity = Math.max(0f, Math.min(1f, getPreferences(0).getFloat("ghost_opacity", 0.28f)));
        if (ghostOpacity > 0f) lastNonzeroGhostOpacity = ghostOpacity;
        long preferencesDoneNs = SystemClock.elapsedRealtimeNanos();
        projects = new QuickCamProjects(getFilesDir());
        long projectsDoneNs = SystemClock.elapsedRealtimeNanos();
        Arrays.fill(expandedDirtyPages, true);
        findCameras();
        long camerasDoneNs = SystemClock.elapsedRealtimeNanos();
        buildUi();
        long uiDoneNs = SystemClock.elapsedRealtimeNanos();
        android.util.Log.i(LOG_TAG, "startup_preferences_ms=" + elapsedMs(setupStartedNs, preferencesDoneNs)
                + " startup_projects_ms=" + elapsedMs(preferencesDoneNs, projectsDoneNs)
                + " startup_find_cameras_ms=" + elapsedMs(projectsDoneNs, camerasDoneNs)
                + " startup_build_ui_ms=" + elapsedMs(camerasDoneNs, uiDoneNs));
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::handleBackNavigation);
        }
        orientationListener = new OrientationEventListener(this, SensorManager.SENSOR_DELAY_UI) {
            @Override public void onOrientationChanged(int orientation) {
                if (orientation == ORIENTATION_UNKNOWN) return;
                int current = deviceOrientationDegrees;
                if (current != ORIENTATION_UNKNOWN) {
                    int distance = Math.abs(orientation - current);
                    if (Math.min(distance, 360 - distance) < 55) return;
                }
                int snapped = ((orientation + 45) / 90 * 90) % 360;
                if (snapped != current) {
                    deviceOrientationDegrees = snapped;
                    updateCompactOrientation();
                }
            }
        };
        cameraThread = new HandlerThread("QuickCam camera");
        cameraThread.start();
        cameraHandler = new Handler(cameraThread.getLooper());
        android.util.Log.i(LOG_TAG, "startup_oncreate_ms=" +
                elapsedMs(activityStartedNs, SystemClock.elapsedRealtimeNanos()));
        if (!hasPermission(Manifest.permission.CAMERA)) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, CAMERA_PERMISSION);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        active = true;
        if (secureLaunch && root != null) root.post(secureUnlockCheck);
        startLiveRecoveryIfUnlocked();
        if (orientationListener.canDetectOrientation()) orientationListener.enable();
        if (remainingCapacity != null) remainingCapacity.post(capacityTick);
        if (hasPermission(Manifest.permission.CAMERA) && preview.isAvailable()) {
            cameraHandler.post(this::openCamera);
        }
    }

    @Override protected void onPause() {
        active = false;
        volumeShutterPress = false;
        if (root != null) root.removeCallbacks(secureUnlockCheck);
        orientationListener.disable();
        if (remainingCapacity != null) remainingCapacity.removeCallbacks(capacityTick);
        if (burstChoices != null) burstChoices.dismiss();
        closeProjectEditor();
        closeEditor();
        closeReview();
        cameraHandler.post(this::closeCamera);
        super.onPause();
    }

    @Override protected void onDestroy() {
        destroyed = true;
        cameraHandler.post(() -> {
            closeCamera();
            saves.shutdown();
            liveFinalizeWorker.shutdown();
            liveUploadWorker.shutdown();
        });
        cameraThread.quitSafely();
        reviewLoads.shutdownNow();
        backupWorker.shutdownNow();
        fullReviewLoads.shutdownNow();
        super.onDestroy();
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == CAMERA_PERMISSION) {
            if (hasPermission(Manifest.permission.CAMERA) && active && preview.isAvailable()) {
                cameraHandler.post(this::openCamera);
            } else if (!hasPermission(Manifest.permission.CAMERA)) {
                say("Camera permission is needed to take pictures");
            }
        } else if (requestCode == AUDIO_PERMISSION) {
            // A declined microphone permission still allows a silent video.
            if (!hasPermission(Manifest.permission.RECORD_AUDIO)) say("Microphone unavailable; recording without sound");
            cameraHandler.post(this::startVideo);
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        if (requestCode == SELECT_BACKUP_FOLDER) {
            if (secureLaunch) return;
            Uri folder = data.getData();
            try {
                getContentResolver().takePersistableUriPermission(folder,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                getPreferences(0).edit().putString("backup_folder", folder.toString()).apply();
                say("Backup folder selected");
            } catch (SecurityException error) { say("This folder cannot retain access"); }
            return;
        }
        if (requestCode != CREATE_BACKUP_DOCUMENT && requestCode != OPEN_BACKUP_DOCUMENT) return;
        if (secureLaunch || backupBusy) return;
        Uri document = data.getData();
        try {
            getContentResolver().takePersistableUriPermission(document,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION |
                    (requestCode == CREATE_BACKUP_DOCUMENT ? Intent.FLAG_GRANT_WRITE_URI_PERMISSION : 0));
        } catch (SecurityException ignored) {
            // This provider granted access for the current operation only.
        }
        backupBusy = true;
        Set<String> selected = requestCode == CREATE_BACKUP_DOCUMENT ? keptUris() : Collections.emptySet();
        Set<String> priorKept = requestCode == OPEN_BACKUP_DOCUMENT ? keptUris() : Collections.emptySet();
        say(requestCode == CREATE_BACKUP_DOCUMENT ? "Backing up Kept…" : "Restoring backup…");
        backupWorker.execute(() -> {
            try {
                QuickCamBackup backup = new QuickCamBackup(this, projects, backupLedger());
                QuickCamBackup.Result result;
                if (requestCode == CREATE_BACKUP_DOCUMENT) {
                    try (OutputStream output = getContentResolver().openOutputStream(document, "w")) {
                        if (output == null) throw new java.io.IOException("Backup destination unavailable");
                        result = backup.exportKept(selected, output);
                    }
                    try {
                        try (InputStream check = getContentResolver().openInputStream(document)) {
                            if (check == null) throw new java.io.IOException("Cannot verify backup destination");
                            QuickCamBackup.Result verified = backup.verify(check);
                            if (verified.media != result.media || verified.projects != result.projects)
                                throw new java.io.IOException("Backup verification count changed");
                        }
                        backup.markVerified(result, document);
                    } catch (Exception verifyError) {
                        backup.markRetryable(result);
                        throw verifyError;
                    }
                } else {
                    try (InputStream input = getContentResolver().openInputStream(document)) {
                        if (input == null) throw new java.io.IOException("Backup file unavailable");
                        result = backup.restore(input, priorKept);
                    }
                }
                runOnUiThread(() -> {
                    backupBusy = false;
                    if (requestCode == OPEN_BACKUP_DOCUMENT) {
                        getPreferences(0).edit().putStringSet("kept_media", result.kept)
                                .remove("keep_media").remove("best_shot").apply();
                        galleryLoaded = false;
                        galleryLoading = true;
                        reviewLoads.execute(this::loadRecentShots);
                        reviewLoads.execute(this::loadKeptShots);
                    }
                    new AlertDialog.Builder(this).setTitle("Mosaic QuickCam")
                            .setMessage((requestCode == CREATE_BACKUP_DOCUMENT ? "Backed up " : "Restored ")
                                    + result.media + " media items and " + result.projects + " projects.")
                            .setPositiveButton("OK", null).show();
                });
            } catch (Exception error) {
                android.util.Log.e(LOG_TAG, "Backup operation failed", error);
                runOnUiThread(() -> {
                    backupBusy = false;
                    new AlertDialog.Builder(this).setTitle("Backup failed")
                            .setMessage(error.getMessage() == null ? "The backup could not finish" : error.getMessage())
                            .setPositiveButton("OK", null).show();
                });
            }
        });
    }

    private void chooseBackupDocument(boolean restore) {
        if (secureLaunch || backupBusy) return;
        if (!restore && keptUris().isEmpty()) { say("Mark items as Keep first"); return; }
        Intent intent = new Intent(restore ? Intent.ACTION_OPEN_DOCUMENT : Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/zip");
        if (!restore) intent.putExtra(Intent.EXTRA_TITLE,
                "MosaicQuickCam_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                        .format(new Date()) + ".qcbak.zip");
        try { startActivityForResult(intent, restore ? OPEN_BACKUP_DOCUMENT : CREATE_BACKUP_DOCUMENT); }
        catch (Exception error) { say("No file picker available"); }
    }

    private void chooseBackupFolder() {
        if (secureLaunch || backupBusy) return;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION |
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION |
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try { startActivityForResult(intent, SELECT_BACKUP_FOLDER); }
        catch (Exception error) { say("No folder picker available"); }
    }

    private void backupKeptToFolder() {
        if (secureLaunch || backupBusy) return;
        String savedFolder = getPreferences(0).getString("backup_folder", null);
        if (savedFolder == null) { chooseBackupFolder(); return; }
        Set<String> selected = keptUris();
        if (selected.isEmpty()) { say("Mark items as Keep first"); return; }
        backupBusy = true;
        say("Backing up Kept…");
        Uri tree = Uri.parse(savedFolder);
        backupWorker.execute(() -> {
            QuickCamBackup backup = new QuickCamBackup(this, projects, backupLedger());
            QuickCamBackup.Result exported = null;
            try {
                QuickCamDocumentSink sink = new QuickCamDocumentSink(getContentResolver(), tree);
                String name = "MosaicQuickCam_" + System.currentTimeMillis() + ".qcbak.zip";
                Uri destination = sink.create(name, "application/zip");
                try (OutputStream output = getContentResolver().openOutputStream(destination, "w")) {
                    if (output == null) throw new java.io.IOException("Backup folder write unavailable");
                    exported = backup.exportKept(selected, output);
                }
                Uri confirmed = sink.waitForVerified(name, backup, exported.media, exported.projects,
                        5 * 60_000L);
                backup.markVerified(exported, confirmed);
                QuickCamBackup.Result finished = exported;
                runOnUiThread(() -> {
                    backupBusy = false;
                    new AlertDialog.Builder(this).setTitle("Mosaic QuickCam")
                            .setMessage("Verified " + finished.media + " media items and "
                                    + finished.projects + " projects in the backup folder.")
                            .setPositiveButton("OK", null).show();
                });
            } catch (Exception error) {
                if (exported != null) try { backup.markRetryable(exported); }
                    catch (Exception ignored) { }
                android.util.Log.e(LOG_TAG, "Folder backup failed", error);
                runOnUiThread(() -> {
                    backupBusy = false;
                    new AlertDialog.Builder(this).setTitle("Backup incomplete")
                            .setMessage(error.getMessage() == null ? "Could not verify backup" : error.getMessage())
                            .setPositiveButton("OK", null).show();
                });
            }
        });
    }

    private void restoreLatestLiveVideo() {
        if (secureLaunch || backupBusy) return;
        String saved = getPreferences(0).getString("backup_folder", null);
        if (saved == null) { say("Choose a backup folder first"); return; }
        backupBusy = true;
        say("Restoring live video…");
        backupWorker.execute(() -> {
            Uri output = null;
            try {
                output = newMedia("video/mp4", "VID_RESTORED_", ".mp4",
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI);
                QuickCamLiveRestore.Result restored = QuickCamLiveRestore.restoreLatest(
                        getContentResolver(), Uri.parse(saved), getCacheDir(), output);
                publishMedia(output);
                Uri resultUri = output;
                runOnUiThread(() -> {
                    backupBusy = false;
                    addShot(resultUri);
                    updateCapacityEstimate();
                    new AlertDialog.Builder(this).setTitle("Mosaic QuickCam")
                            .setMessage("Restored video from " + restored.parts +
                                    " verified segments.")
                            .setPositiveButton("OK", null).show();
                });
            } catch (Exception error) {
                if (output != null) try { getContentResolver().delete(output, null, null); }
                    catch (Exception ignored) { }
                android.util.Log.e(LOG_TAG, "Live video restore failed", error);
                runOnUiThread(() -> {
                    backupBusy = false;
                    new AlertDialog.Builder(this).setTitle("Restore failed")
                            .setMessage(error.getMessage() == null ?
                                    "The live video could not be restored" : error.getMessage())
                            .setPositiveButton("OK", null).show();
                });
            }
        });
    }

    private void disconnectBackupFolder() {
        String saved = getPreferences(0).getString("backup_folder", null);
        if (saved == null || backupBusy) return;
        Uri tree = Uri.parse(saved);
        try {
            getContentResolver().releasePersistableUriPermission(tree,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (SecurityException ignored) { }
        getPreferences(0).edit().remove("backup_folder").putBoolean("live_video_backup", false).apply();
        say("Backup folder disconnected");
    }

    @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            if (volumeShutterPress) return true;
            if (event.getRepeatCount() == 0 && volumeKeysUseShutter()) {
                volumeShutterPress = true;
                captureShutter();
                return true;
            }
            AudioManager audio = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (audio != null) {
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                        keyCode == KeyEvent.KEYCODE_VOLUME_UP ?
                                AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER,
                        AudioManager.FLAG_SHOW_UI);
                return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override public boolean onKeyUp(int keyCode, KeyEvent event) {
        if ((keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP)
                && volumeShutterPress) {
            volumeShutterPress = false;
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP)
            return true;
        return super.onKeyUp(keyCode, event);
    }

    private boolean volumeKeysUseShutter() {
        return active && !destroyed && review == null && projectEditor == null && editor == null &&
                galleryPosition != 2 && !recording && !preparingVideo &&
                preview != null && preview.isAvailable();
    }

    @Override public void onBackPressed() { handleBackNavigation(); }

    private void handleBackNavigation() {
        if (editor != null) { closeEditor(); return; }
        if (projectEditor != null) { projectEditor.requestLeave(this::closeProjectEditor); return; }
        if (review != null) { closeReview(); return; }
        if (galleryPosition == 2) { setGalleryPosition(1); return; }
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER_HORIZONTAL);
        panel.setPadding(dp(22), dp(24), dp(22), dp(22));
        GradientDrawable card = new GradientDrawable();
        card.setColor(0xFF292B30);
        card.setCornerRadius(dp(18));
        card.setStroke(dp(1), 0xFF5A5D64);
        panel.setBackground(card);
        ImageView cameraMark = new ImageView(this);
        cameraMark.setImageDrawable(new QuickCamIcon(QuickCamIcon.Shape.CAMERA));
        panel.addView(cameraMark, new LinearLayout.LayoutParams(dp(42), dp(42)));
        TextView title = new TextView(this);
        title.setText("Mosaic QuickCam");
        title.setTextColor(Color.WHITE);
        title.setTextSize(21);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(-1, -2);
        titleParams.setMargins(0, dp(12), 0, dp(27));
        panel.addView(title, titleParams);
        LinearLayout actions = new LinearLayout(this);
        Button cancel = new Button(this);
        cancel.setAllCaps(false);
        cancel.setText("Cancel");
        cancel.setTextColor(Color.WHITE);
        GradientDrawable cancelFace = new GradientDrawable();
        cancelFace.setColor(0xFF4A4D54);
        cancelFace.setCornerRadius(dp(12));
        cancel.setBackground(cancelFace);
        actions.addView(cancel, new LinearLayout.LayoutParams(0, dp(52), 1));
        actions.addView(new View(this), new LinearLayout.LayoutParams(dp(20), 1));
        Button quit = new Button(this);
        quit.setAllCaps(false);
        quit.setText("Quit");
        quit.setTextColor(Color.WHITE);
        GradientDrawable quitFace = new GradientDrawable();
        quitFace.setColor(0xFF476B8A);
        quitFace.setCornerRadius(dp(12));
        quit.setBackground(quitFace);
        actions.addView(quit, new LinearLayout.LayoutParams(0, dp(52), 1));
        panel.addView(actions, new LinearLayout.LayoutParams(-1, -2));
        AlertDialog dialog = new AlertDialog.Builder(this).create();
        dialog.setView(panel, 0, 0, 0, 0);
        cancel.setOnClickListener(view -> dialog.dismiss());
        quit.setOnClickListener(view -> { dialog.dismiss(); finish(); });
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            dialog.getWindow().setLayout(Math.min(dp(340), getResources().getDisplayMetrics().widthPixels - dp(32)), -2);
        }
    }

    private boolean hasPermission(String permission) {
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private void findCameras() {
        try {
            for (String id : manager.getCameraIdList()) {
                Integer facing = manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK && rearId == null) rearId = id;
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_FRONT && frontId == null) frontId = id;
            }
        } catch (CameraAccessException e) {
            say("Camera list unavailable: " + e.getMessage());
        }
    }

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                view.setPadding(0, bars.top, 0, bars.bottom);
            } else {
                view.setPadding(0, insets.getSystemWindowInsetTop(), 0, insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
        preview = new TextureView(this) {
            @Override public boolean performClick() {
                super.performClick();
                return true;
            }
        };
        preview.setContentDescription("Camera preview. Tap to focus; hold to show camera settings");
        preview.setOnClickListener(v -> tapToFocus(previewDownX > 0 ? previewDownX : preview.getWidth()/2f,
                previewDownY > 0 ? previewDownY : preview.getHeight()/2f));
        preview.setOnLongClickListener(v -> {
            if (hud.getVisibility() != View.VISIBLE) ensureHudControls();
            hud.setVisibility(hud.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
            return true;
        });
        installPreviewTouch();
        preview.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
                if (active && hasPermission(Manifest.permission.CAMERA)) cameraHandler.post(QuickCamActivity.this::openCamera);
            }
            @Override public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {
                configurePreviewTransform();
            }
            @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
                cameraHandler.post(QuickCamActivity.this::closeCamera);
                return true;
            }
            @Override public void onSurfaceTextureUpdated(SurfaceTexture surface) {
                if (firstPreviewPending) {
                    firstPreviewPending = false;
                    long now = SystemClock.elapsedRealtimeNanos();
                    android.util.Log.i(LOG_TAG, "first_preview_from_launch_ms=" + elapsedMs(activityStartedNs, now)
                            + " camera_open_to_preview_ms=" + elapsedMs(cameraOpenStartedNs, now));
                    if (!fullyDrawnReported) {
                        fullyDrawnReported = true;
                        reportFullyDrawn();
                    }
                    if (!secureLaunch && !galleryLoaded && !galleryLoading) {
                        galleryLoading = true;
                        reviewLoads.execute(QuickCamActivity.this::loadRecentShots);
                    }
                }
            }
        });
        root.addView(preview, new FrameLayout.LayoutParams(-1, -1));
        ghostImage = new ImageView(this);
        ghostImage.setScaleType(ImageView.ScaleType.CENTER_CROP);
        ghostImage.setAlpha(ghostOpacity);
        ghostImage.setVisibility(View.GONE);
        root.addView(ghostImage, new FrameLayout.LayoutParams(-1, -1));
        gridView = new View(this) {
            private final android.graphics.Paint paint = new android.graphics.Paint(1);
            @Override protected void onDraw(android.graphics.Canvas canvas) {
                paint.setColor(0x99FFFFFF);
                paint.setStrokeWidth(dp(1));
                canvas.drawLine(getWidth()/3f, 0, getWidth()/3f, getHeight(), paint);
                canvas.drawLine(getWidth()*2/3f, 0, getWidth()*2/3f, getHeight(), paint);
                canvas.drawLine(0, getHeight()/3f, getWidth(), getHeight()/3f, paint);
                canvas.drawLine(0, getHeight()*2/3f, getWidth(), getHeight()*2/3f, paint);
            }
        };
        gridView.setVisibility(View.GONE);
        root.addView(gridView, new FrameLayout.LayoutParams(-1, -1));
        buildHud();

        LinearLayout bottom = new LinearLayout(this) {
            private float startX, startY;
            private boolean verticalDrag;
            private boolean dragAllowed;
            @Override public boolean onInterceptTouchEvent(MotionEvent event) {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    startX = event.getX(); startY = event.getRawY(); verticalDrag = false;
                    dragAllowed = actionRow == null || event.getY() < actionRow.getTop();
                } else if (event.getActionMasked() == MotionEvent.ACTION_MOVE && dragAllowed && !secureLaunch &&
                        Math.abs(event.getRawY() - startY) > dp(20) &&
                        Math.abs(event.getRawY() - startY) > Math.abs(event.getX() - startX)) {
                    verticalDrag = true;
                    dragGallery(1, event.getRawY() - startY);
                    return true;
                }
                return super.onInterceptTouchEvent(event);
            }
            @Override public boolean onTouchEvent(MotionEvent event) {
                if (verticalDrag) {
                    if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
                        dragGallery(1, event.getRawY() - startY);
                    } else if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                        finishGalleryDrag(1, event.getRawY() - startY);
                        verticalDrag = false;
                    } else if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                        resetGalleryDrag(1); verticalDrag = false;
                    }
                    return true;
                }
                return super.onTouchEvent(event);
            }
        };
        cameraBottom = bottom;
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setPadding(dp(8), dp(8), dp(8), dp(12));
        bottom.setBackgroundColor(0xCC111111);
        FrameLayout.LayoutParams bottomParams = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        root.addView(bottom, bottomParams);

        status = new TextView(this);
        status.setTextColor(Color.WHITE);
        status.setTextSize(15);
        status.setText("Opening camera…");
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setPadding(dp(8), 0, dp(8), dp(8));
        status.setGravity(Gravity.CENTER_VERTICAL);
        status.setSingleLine(true);
        status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        remainingCapacity = new TextView(this);
        remainingCapacity.setTextColor(0xFFCCCCCC);
        remainingCapacity.setTextSize(11);
        remainingCapacity.setGravity(Gravity.CENTER_VERTICAL);
        remainingCapacity.setVisibility(View.GONE);
        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusLayout = new LinearLayout.LayoutParams(0, dp(48), 1.8f);
        statusRow.addView(status, statusLayout);
        statusRow.addView(remainingCapacity, new LinearLayout.LayoutParams(0, dp(48), 1f));
        installGalleryStatusDrag(status);
        installGalleryStatusDrag(remainingCapacity);
        installGalleryStatusDrag(statusRow);
        if (!secureLaunch) {
            scopeButton = menuButton("Now ▾", "Choose Now, Gallery or Kept", statusRow, this::showScopeMenu);
            filterButton = menuButton("All ▾", "Filter the roll by media or capture mode", statusRow, this::showFilterMenu);
        }
        bottom.addView(statusRow);
        updateCapacityEstimate();

        installShotStrip(bottom, -1);

        LinearLayout actions = new LinearLayout(this);
        actionRow = actions;
        actions.setGravity(Gravity.CENTER_VERTICAL);
        bottom.addView(actions);
        switchButton = button("Switch\nto Face", "Switch to face camera", actions, () -> {
            if (frontId == null || rearId == null) return;
            useFront = !useFront;
            updateSwitchButton();
            cameraHandler.post(() -> { closeCamera(); openCamera(); });
        });
        switchButton.setTextSize(14);
        switchButton.setGravity(Gravity.CENTER);
        updateSwitchButton();
        photoButton = button("Take Photo", "Take a photo", actions, this::captureShutter);
        modeButton = button("Single Shot", "Choose capture mode", actions, this::toggleBurstMode);
        videoButton = button("Start Video", "Start video recording", actions, this::toggleVideo);
        photoButton.setTextSize(13);
        videoButton.setTextSize(13);
        pauseButton = button("Pause", "Pause video recording", actions, this::toggleRecordingPause);
        pauseButton.setVisibility(View.GONE);
        photoGlyph = icon(photoButton, QuickCamIcon.Shape.CAMERA);
        icon(videoButton, QuickCamIcon.Shape.RECORD);
        installBurstChooser();
        updateModeButton();
        switchButton.setEnabled(frontId != null && rearId != null);
        buildCompactControls();
        setContentView(root);
    }

    private void installShotStrip(LinearLayout bottom, int index) {
        shotScroll = new HorizontalScrollView(this) {
                private float startX, startY;
                private boolean verticalDrag;
                @Override public boolean onInterceptTouchEvent(MotionEvent event) {
                    if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                        startX = event.getX(); startY = event.getRawY(); verticalDrag = false;
                    } else if (event.getActionMasked() == MotionEvent.ACTION_MOVE &&
                            Math.abs(event.getRawY() - startY) > dp(20) &&
                            Math.abs(event.getRawY() - startY) > Math.abs(event.getX() - startX)) {
                        verticalDrag = true;
                        dragGallery(1, event.getRawY() - startY);
                        return true;
                    }
                    return super.onInterceptTouchEvent(event);
                }
                @Override public boolean onTouchEvent(MotionEvent event) {
                    if (verticalDrag) {
                        if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
                            dragGallery(1, event.getRawY() - startY);
                        } else if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                            finishGalleryDrag(1, event.getRawY() - startY);
                            verticalDrag = false;
                        } else if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                            resetGalleryDrag(1); verticalDrag = false;
                        }
                        return true;
                    }
                    return super.onTouchEvent(event);
                }
        };
        shotScroll.setHorizontalScrollBarEnabled(false);
        shotScroll.setOnScrollChangeListener((view, x, y, oldX, oldY) ->
                requestVisibleShotThumbnails());
        shotStrip = new LinearLayout(this);
        shotStrip.setOrientation(LinearLayout.HORIZONTAL);
        shotScroll.addView(shotStrip);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, dp(76));
        if (index < 0) bottom.addView(shotScroll, params);
        else bottom.addView(shotScroll, index, params);
    }

    private void promoteSecureGalleryIfUnlocked() {
        if (!secureLaunch) return;
        android.app.KeyguardManager keyguard =
                (android.app.KeyguardManager) getSystemService(KEYGUARD_SERVICE);
        if (keyguard == null || keyguard.isDeviceLocked() || keyguard.isKeyguardLocked()) return;
        secureLaunch = false;
        setShowWhenLocked(false);
        setTurnScreenOn(false);
        startLiveRecoveryIfUnlocked();
        LinearLayout statusRow = (LinearLayout) status.getParent();
        scopeButton = menuButton("Now ▾", "Choose Now, Gallery or Kept", statusRow, this::showScopeMenu);
        filterButton = menuButton("All ▾", "Filter the roll by media or capture mode", statusRow,
                this::showFilterMenu);
        synchronizeProjects();
        renderShotStrip();
        updateCapacityEstimate();
        if (!galleryLoaded && !galleryLoading) {
            galleryLoading = true;
            reviewLoads.execute(this::loadRecentShots);
        }
    }

    private Button menuButton(String label, String description, LinearLayout parent, Runnable action) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(label);
        button.setTextSize(14);
        button.setPadding(0, 0, 0, 0);
        button.setMinWidth(0);
        button.setContentDescription(description);
        button.setOnClickListener(view -> action.run());
        parent.addView(button, new LinearLayout.LayoutParams(0, dp(48), 1));
        return button;
    }

    private void installGalleryStatusDrag(View target) {
        target.setOnTouchListener(new View.OnTouchListener() {
            private float downY;
            @Override public boolean onTouch(View view, MotionEvent event) {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    downY = event.getRawY();
                    view.getParent().requestDisallowInterceptTouchEvent(true);
                    return true;
                }
                if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
                    dragGallery(1, event.getRawY() - downY);
                    return true;
                }
                if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                    finishGalleryDrag(1, event.getRawY() - downY);
                    return true;
                }
                if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) resetGalleryDrag(1);
                return true;
            }
        });
    }

    private void buildCompactControls() {
        compactPanel = new FrameLayout(this);
        compactPanel.setClipChildren(false);
        compactPanel.setVisibility(View.GONE);
        compactPanel.setOnTouchListener((view, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                galleryDragY = event.getRawY(); return true;
            }
            if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
                dragGallery(0, event.getRawY() - galleryDragY); return true;
            }
            if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                finishGalleryDrag(0, event.getRawY() - galleryDragY); return true;
            }
            if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) resetGalleryDrag(0);
            return true;
        });
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER);
        column.setClipChildren(false);
        LinearLayout buttons = new LinearLayout(this);
        buttons.setGravity(Gravity.CENTER);
        buttons.setClipChildren(false);
        compactMain = new Button(this);
        compactMain.setText("");
        compactMain.setTranslationY(-dp(12));
        compactMain.setContentDescription("Take a photo. Hold and slide up for Record");
        compactMain.setOnClickListener(view -> {
            if (recording) toggleRecordingPause();
            else captureShutter();
        });
        compactMain.setOnTouchListener((view, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                compactHoldTriggered = false;
                compactDownY = event.getRawY();
                compactMain.postDelayed(() -> {
                    if (compactMain.isPressed() && (recordingPaused || !recording)) {
                        compactHoldTriggered = true;
                        showCompactChoice();
                    }
                }, ViewConfiguration.getLongPressTimeout());
                return false;
            }
            if (event.getActionMasked() == MotionEvent.ACTION_UP && compactChoice != null && compactChoice.isShowing()) {
                boolean selected = event.getRawY() < compactDownY - dp(28);
                compactChoice.dismiss();
                if (selected) chooseCompactAlternative();
                return true;
            }
            if (event.getActionMasked() == MotionEvent.ACTION_CANCEL && compactChoice != null) compactChoice.dismiss();
            return false;
        });
        buttons.addView(compactMain, new LinearLayout.LayoutParams(dp(96), dp(96)));
        compactStop = new Button(this);
        compactStop.setText("");
        compactStop.setContentDescription("Stop video recording");
        compactStop.setOnClickListener(view -> toggleVideo());
        compactStop.setVisibility(View.GONE);
        buttons.addView(compactStop, new LinearLayout.LayoutParams(dp(78), dp(78)));
        column.addView(buttons);
        compactPanel.addView(column, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        root.addView(compactPanel, new FrameLayout.LayoutParams(-1, dp(156), Gravity.BOTTOM));
        updateCompactCaptureControls();
    }

    private void showCompactChoice() {
        if (compactChoice != null && compactChoice.isShowing()) return;
        Button choice = new Button(this);
        choice.setAllCaps(false);
        choice.setText(recordingPaused ? "Photo" : "Record");
        choice.setContentDescription(recordingPaused ? "Stop recording and return to photo" : "Start video recording");
        icon(choice, recordingPaused ? QuickCamIcon.Shape.CAMERA : QuickCamIcon.Shape.RECORD);
        choice.setOnClickListener(view -> { compactChoice.dismiss(); chooseCompactAlternative(); });
        compactChoice = new PopupWindow(choice, dp(140), dp(64), false);
        compactChoice.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0xFF222222));
        compactChoice.setOutsideTouchable(true);
        compactChoice.showAtLocation(root, Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM, 0, dp(150));
    }

    private void chooseCompactAlternative() {
        if (recordingPaused) toggleVideo();
        else if (!recording) toggleVideo();
    }

    private void updateCompactCaptureControls() {
        if (compactMain == null) return;
        QuickCamIcon.Shape shape = recording ? recordingPaused ? QuickCamIcon.Shape.RECORD :
                QuickCamIcon.Shape.PAUSE : intervalRemaining > 0 ? QuickCamIcon.Shape.STOP : QuickCamIcon.Shape.CAMERA;
        QuickCamIcon icon = new QuickCamIcon(shape);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(0xFF555555);
        circle.setStroke(dp(3), 0xFFE0E0E0);
        LayerDrawable shutter = new LayerDrawable(new Drawable[]{circle, icon});
        shutter.setLayerSize(1, dp(42), dp(42));
        shutter.setLayerGravity(1, Gravity.CENTER);
        compactMain.setBackground(shutter);
        compactMain.setCompoundDrawables(null, null, null, null);
        compactMain.setContentDescription(recording ? recordingPaused ?
                "Resume video. Hold and slide up for Photo" : "Pause video" :
                intervalRemaining > 0 ? "Stop interval capture" : "Take a photo. Hold and slide up for Record");
        compactStop.setVisibility(recordingPaused ? View.VISIBLE : View.GONE);
        QuickCamIcon stop = new QuickCamIcon(QuickCamIcon.Shape.STOP);
        stop.setBounds(0, 0, dp(34), dp(34));
        compactStop.setCompoundDrawables(null, stop, null, null);
    }

    private void updateCompactOrientation() {
        if (compactMain == null) return;
        int device = deviceOrientationDegrees;
        int display = getWindowManager().getDefaultDisplay().getRotation() * 90;
        int target = device == OrientationEventListener.ORIENTATION_UNKNOWN ? 0 :
                QuickCamOrientation.iconDegrees(display, device);
        boolean landscapeLayout = display % 180 != 0 && device != OrientationEventListener.ORIENTATION_UNKNOWN &&
                device % 180 != 0;
        FrameLayout.LayoutParams panelParams = (FrameLayout.LayoutParams) compactPanel.getLayoutParams();
        panelParams.width = landscapeLayout ? dp(210) : -1;
        panelParams.height = landscapeLayout ? -1 : dp(156);
        panelParams.gravity = landscapeLayout ? (device == 90 ? Gravity.RIGHT : Gravity.LEFT) : Gravity.BOTTOM;
        compactPanel.setLayoutParams(panelParams);
        FrameLayout.LayoutParams columnParams = (FrameLayout.LayoutParams) compactPanel.getChildAt(0).getLayoutParams();
        columnParams.gravity = landscapeLayout ? Gravity.CENTER : Gravity.BOTTOM;
        compactPanel.getChildAt(0).setLayoutParams(columnParams);
        compactMain.setTranslationY(landscapeLayout ? 0 : -dp(12));
        for (Button button : new Button[]{compactMain, compactStop}) {
            if (button == null) continue;
            float current = button.getRotation();
            float delta = ((target - current + 540f) % 360f) - 180f;
            if (compactPanel.getVisibility() == View.VISIBLE) {
                button.animate().rotation(current + delta).setDuration(240).start();
            } else button.setRotation(target);
        }
        if (photoGlyph != null) {
            if (photoGlyphAnimator != null) photoGlyphAnimator.cancel();
            float current = photoGlyph.getRotationDegrees();
            float delta = ((target - current + 540f) % 360f) - 180f;
            if (photoButton.isShown()) {
                photoGlyphAnimator = ValueAnimator.ofFloat(current, current + delta);
                photoGlyphAnimator.setDuration(240);
                photoGlyphAnimator.addUpdateListener(animation ->
                        photoGlyph.setRotationDegrees((float) animation.getAnimatedValue()));
                photoGlyphAnimator.start();
            } else photoGlyph.setRotationDegrees(target);
        }
    }

    private void dragGallery(int from, float dy) {
        if (galleryPosition != from) return;
        if (from == 1) {
            if (dy > 0) {
                if (expandedPanel != null) expandedPanel.setVisibility(View.GONE);
                compactPanel.setVisibility(View.VISIBLE);
                compactPanel.setAlpha(Math.min(1f, dy / dp(110)));
                cameraBottom.bringToFront();
                cameraBottom.setTranslationY(Math.min(cameraBottom.getHeight(), dy));
            } else if (dy < 0 && !secureLaunch) {
                cameraBottom.setTranslationY(0);
                compactPanel.setVisibility(View.GONE);
                if (expandedPanel == null) buildExpandedGallery();
                expandedPanel.setVisibility(View.VISIBLE);
                expandedPanel.bringToFront();
                expandedPanel.setTranslationY(Math.max(0, cameraBottom.getTop() + dy));
            }
        } else if (from == 0 && dy < 0) {
            cameraBottom.setVisibility(View.VISIBLE);
            cameraBottom.bringToFront();
            cameraBottom.setTranslationY(Math.max(0, cameraBottom.getHeight() + dy));
            compactPanel.setAlpha(Math.max(0f, 1f + dy / cameraBottom.getHeight()));
        } else if (from == 2 && dy > 0) {
            cameraBottom.setVisibility(View.VISIBLE);
            expandedPanel.bringToFront();
            expandedPanel.setTranslationY(Math.min(root.getHeight(), dy));
        }
    }

    private void finishGalleryDrag(int from, float dy) {
        if (galleryPosition != from) return;
        if (Math.abs(dy) > dp(20)) dragGallery(from, dy);
        if (from == 1 && dy > dp(55)) {
            cameraBottom.animate().translationY(cameraBottom.getHeight()).setDuration(170)
                    .withEndAction(() -> setGalleryPosition(0)).start();
        } else if (from == 1 && dy < -dp(55) && !secureLaunch) {
            expandedPanel.animate().translationY(0).setDuration(170)
                    .withEndAction(() -> setGalleryPosition(2)).start();
        } else if (from == 0 && dy < -dp(55)) {
            cameraBottom.animate().translationY(0).setDuration(170)
                    .withEndAction(() -> setGalleryPosition(1)).start();
        } else if (from == 2 && dy > dp(55)) {
            expandedPanel.animate().translationY(root.getHeight()).setDuration(170)
                    .withEndAction(() -> setGalleryPosition(1)).start();
        } else resetGalleryDrag(from);
    }

    private void resetGalleryDrag(int from) {
        cameraBottom.animate().cancel();
        cameraBottom.setTranslationY(0);
        compactPanel.setAlpha(1f);
        if (expandedPanel != null) {
            expandedPanel.animate().cancel();
            expandedPanel.setTranslationY(0);
            expandedPanel.setVisibility(galleryPosition == 2 ? View.VISIBLE : View.GONE);
        }
        cameraBottom.setVisibility(galleryPosition == 1 ? View.VISIBLE : View.GONE);
        compactPanel.setVisibility(galleryPosition == 0 ? View.VISIBLE : View.GONE);
    }

    private void setGalleryPosition(int position) {
        if (position == 2 && secureLaunch) return;
        if (position == galleryPosition) return;
        galleryPosition = position;
        cameraBottom.setVisibility(position == 1 ? View.VISIBLE : View.GONE);
        compactPanel.setVisibility(position == 0 ? View.VISIBLE : View.GONE);
        if (position == 2) {
            expandedOpenedNs = SystemClock.elapsedRealtimeNanos();
            expandedReadyRevision++;
            expandedReadyArmed = false;
            expandedReadyReported = false;
            if (expandedPanel == null) buildExpandedGallery();
            expandedPanel.setVisibility(View.VISIBLE);
            expandedPanel.bringToFront();
            long started = SystemClock.elapsedRealtimeNanos();
            renderExpandedGallery();
            maybeReportExpandedReady();
            android.util.Log.i(LOG_TAG, "gallery_open_render_ms=" +
                    elapsedMs(started, SystemClock.elapsedRealtimeNanos()));
        } else if (expandedPanel != null) expandedPanel.setVisibility(View.GONE);
        if (position == 0) { updateCompactCaptureControls(); updateCompactOrientation(); }
        resetGalleryDrag(position);
    }

    private void buildExpandedGallery() {
        expandedPanel = new FrameLayout(this);
        expandedPanel.setBackgroundColor(Color.BLACK);
        expandedPanel.setVisibility(View.GONE);
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        expandedPanel.addView(column, new FrameLayout.LayoutParams(-1, -1));
        View drag = new View(this);
        drag.setContentDescription("Drag down to return to camera and gallery strip");
        drag.setOnTouchListener((view, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                galleryDragY = event.getRawY(); return true;
            }
            if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
                dragGallery(2, event.getRawY() - galleryDragY); return true;
            }
            if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                if (event.getRawY() - galleryDragY > dp(15)) finishGalleryDrag(2, event.getRawY() - galleryDragY);
                else resetGalleryDrag(2);
                return true;
            }
            if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) resetGalleryDrag(2);
            return true;
        });
        column.addView(drag, new LinearLayout.LayoutParams(-1, dp(24)));
        LinearLayout filters = new LinearLayout(this);
        column.addView(filters);
        expandedScope = menuButton("Now ▾", "Choose gallery scope", filters,
                () -> showScopeMenu(expandedScope));
        expandedFilter = menuButton("All ▾", "Choose gallery media filter", filters,
                () -> showFilterMenu(expandedFilter));
        installExpandedHeaderDrag(filters);
        installExpandedHeaderDrag(expandedScope);
        installExpandedHeaderDrag(expandedFilter);
        expandedScope.setText(new String[]{"Now", "Gallery", "Kept"}[scopeMode] + " ▾");
        expandedFilter.setText(FILTER_NAMES[mediaFilter] + " ▾");
        expandedPages = new FrameLayout(this);
        column.addView(expandedPages, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(expandedPanel, new FrameLayout.LayoutParams(-1, -1));
    }

    private void prewarmExpandedGallery() {
        if (destroyed || secureLaunch || galleryPosition == 2 || root == null) return;
        if (expandedPanel != null && expandedPanel.getVisibility() == View.VISIBLE) return;
        long started = SystemClock.elapsedRealtimeNanos();
        if (expandedPanel == null) buildExpandedGallery();
        renderExpandedGallery(true);
        android.util.Log.i(LOG_TAG, "gallery_prewarm_ms=" +
                elapsedMs(started, SystemClock.elapsedRealtimeNanos()));
    }

    private void createExpandedPage(int page) {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setOnScrollChangeListener((view, x, y, oldX, oldY) ->
                requestVisibleExpandedThumbnails(page));
        LinearLayout items = new LinearLayout(this);
        items.setOrientation(LinearLayout.VERTICAL);
        items.setPadding(dp(5), dp(5), dp(5), dp(8));
        scroll.addView(items);
        expandedScrolls[page] = scroll;
        expandedItemPages[page] = items;
        expandedPages.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
    }

    private void installExpandedHeaderDrag(View target) {
        target.setOnTouchListener(new View.OnTouchListener() {
            private float downY;
            @Override public boolean onTouch(View view, MotionEvent event) {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    downY = event.getRawY();
                    view.getParent().requestDisallowInterceptTouchEvent(true);
                    return true;
                }
                if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
                    dragGallery(2, Math.max(0, event.getRawY() - downY));
                    return true;
                }
                if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                    float dy = event.getRawY() - downY;
                    if (dy > dp(15)) finishGalleryDrag(2, dy);
                    else { resetGalleryDrag(2); if (view instanceof Button) view.performClick(); }
                    return true;
                }
                if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) resetGalleryDrag(2);
                return true;
            }
        });
    }

    private void installEmptyExpandedDrag(View target, ScrollView scroll) {
        target.setOnTouchListener(new View.OnTouchListener() {
            private float downY;
            private boolean armed;
            @Override public boolean onTouch(View view, MotionEvent event) {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    armed = false;
                    if (scroll.canScrollVertically(1) || scroll.canScrollVertically(-1)) return false;
                    armed = true;
                    downY = event.getRawY();
                    view.getParent().requestDisallowInterceptTouchEvent(true);
                    return true;
                }
                if (!armed) return false;
                if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
                    dragGallery(2, Math.max(0, event.getRawY() - downY));
                    return true;
                }
                if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                    armed = false;
                    float dy = event.getRawY() - downY;
                    if (dy > dp(15)) finishGalleryDrag(2, dy);
                    else resetGalleryDrag(2);
                    return true;
                }
                if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                    armed = false;
                    resetGalleryDrag(2);
                }
                return true;
            }
        });
    }

    private void renderExpandedGallery() { renderExpandedGallery(false); }

    private void renderExpandedGallery(boolean prewarm) {
        if (expandedPages == null || (!prewarm && expandedPanel.getVisibility() != View.VISIBLE)) return;
        if (expandedPagesScope != scopeMode) {
            expandedPages.removeAllViews();
            Arrays.fill(expandedScrolls, null);
            Arrays.fill(expandedItemPages, null);
            Arrays.fill(expandedHasMediaPages, false);
            Arrays.fill(expandedDirtyPages, true);
            Arrays.fill(expandedThumbnailRequestQueued, false);
            expandedPagesScope = scopeMode;
        }
        int page = mediaFilter;
        buildExpandedPage(page);
        for (int i = 0; i < expandedScrolls.length; i++) {
            if (expandedScrolls[i] != null) expandedScrolls[i].setVisibility(i == page ? View.VISIBLE : View.GONE);
        }
        expandedItems = expandedItemPages[page];
        queueVisibleExpandedThumbnails(page);
        if (page == 0 && !expandedPrebuildQueued && (expandedDirtyPages[1] || expandedDirtyPages[2])) {
            expandedPrebuildQueued = true;
            int pendingScope = expandedPagesScope;
            expandedPages.post(() -> {
                expandedPrebuildQueued = false;
                if (destroyed || expandedPagesScope != pendingScope) return;
                buildExpandedPage(1);
                buildExpandedPage(2);
            });
        }
    }

    private void buildExpandedPage(int page) {
        if (expandedScrolls[page] == null) createExpandedPage(page);
        expandedScrolls[page].setVisibility(page == mediaFilter ? View.VISIBLE : View.GONE);
        if (!expandedDirtyPages[page]) return;
        LinearLayout items = expandedItemPages[page];
        ScrollView scroll = expandedScrolls[page];
        items.setOnTouchListener(null);
        scroll.setOnTouchListener(null);
        items.removeAllViews();
        ArrayList<MediaEntry> visible = new ArrayList<>();
        for (MediaEntry entry : mediaEntries) if (visibleInRoll(entry, page)) visible.add(entry);
        visible.sort(this::newestFirst);
        expandedHasMediaPages[page] = !visible.isEmpty();
        if (visible.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(scopeMode == 0 ? "No captures yet" : "No media in this view");
            empty.setTextColor(0xFFCCCCCC);
            empty.setGravity(Gravity.CENTER);
            items.addView(empty, new LinearLayout.LayoutParams(-1, dp(160)));
            installEmptyExpandedDrag(items, scroll);
            installEmptyExpandedDrag(scroll, scroll);
            expandedDirtyPages[page] = false;
            return;
        }
        int tileSize = (getResources().getDisplayMetrics().widthPixels - dp(40)) / 3;
        LinearLayout row = null;
        for (int i = 0; i < visible.size(); i++) {
            if (i % 3 == 0) {
                row = new LinearLayout(this);
                items.addView(row);
            }
            MediaEntry entry = visible.get(i);
            FrameLayout tile = new FrameLayout(this);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(tileSize, tileSize);
            params.setMargins(dp(3), dp(3), dp(3), dp(3));
            row.addView(tile, params);
            ImageView image = new ImageView(this);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            tile.addView(image, new FrameLayout.LayoutParams(-1, -1));
            tile.setTag(entry);
            addMediaBadge(tile, entry, 28, 0);
            tile.setContentDescription("Open " + entryLabel(entry));
            installGalleryTileDrag(tile, entry);
            if (page == mediaFilter && i < 9) requestThumbnail(image, entry);
        }
        installEmptyExpandedDrag(items, scroll);
        installEmptyExpandedDrag(scroll, scroll);
        expandedDirtyPages[page] = false;
        maybeReportExpandedReady();
    }

    private void maybeReportExpandedReady() {
        if (expandedReadyArmed || expandedReadyReported || expandedOpenedNs == 0 ||
                galleryPosition != 2 || expandedPanel == null || expandedItems == null) return;
        int checked = 0;
        for (int row = 0; row < expandedItems.getChildCount() && checked < 6; row++) {
            View child = expandedItems.getChildAt(row);
            if (!(child instanceof LinearLayout)) continue;
            LinearLayout tiles = (LinearLayout) child;
            for (int column = 0; column < tiles.getChildCount() && checked < 6; column++) {
                FrameLayout tile = (FrameLayout) tiles.getChildAt(column);
                ImageView image = (ImageView) tile.getChildAt(0);
                if (image.getDrawable() == null) return;
                checked++;
            }
        }
        if (checked == 0 && expandedHasMediaPages[mediaFilter]) return;
        expandedReadyArmed = true;
        int revision = expandedReadyRevision;
        ViewTreeObserver observer = expandedPanel.getViewTreeObserver();
        observer.addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                if (expandedPanel.getViewTreeObserver().isAlive()) {
                    expandedPanel.getViewTreeObserver().removeOnPreDrawListener(this);
                }
                if (revision == expandedReadyRevision && !expandedReadyReported && galleryPosition == 2) {
                    expandedReadyReported = true;
                    android.util.Log.i(LOG_TAG, "gallery_first_six_predraw_ms=" +
                            elapsedMs(expandedOpenedNs, SystemClock.elapsedRealtimeNanos()));
                }
                return true;
            }
        });
        expandedPanel.invalidate();
    }

    private void installPreviewTouch() {
        preview.setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    previewLongPressed = false;
                    previewMoved = false;
                    previewDownX = event.getX();
                    previewDownY = event.getY();
                    previewDownRawY = event.getRawY();
                    previewHold = () -> {
                        previewLongPressed = true;
                        preview.performLongClick();
                    };
                    preview.postDelayed(previewHold, ViewConfiguration.getLongPressTimeout());
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (previewHold != null && (Math.abs(event.getX() - previewDownX) > dp(20) ||
                            Math.abs(event.getY() - previewDownY) > dp(20))) {
                        preview.removeCallbacks(previewHold);
                        previewHold = null;
                        previewMoved = true;
                    }
                    if (galleryPosition == 0 && !previewLongPressed &&
                            previewDownY > preview.getHeight() - dp(260) &&
                            event.getRawY() - previewDownRawY < -dp(20)) {
                        dragGallery(0, event.getRawY() - previewDownRawY);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (previewHold != null) preview.removeCallbacks(previewHold);
                    previewHold = null;
                    if (galleryPosition == 0 && !previewLongPressed &&
                            previewDownY > preview.getHeight() - dp(260) &&
                            event.getRawY() - previewDownRawY < -dp(20)) {
                        finishGalleryDrag(0, event.getRawY() - previewDownRawY);
                        return true;
                    }
                    if (!previewLongPressed && !previewMoved) view.performClick();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    if (previewHold != null) preview.removeCallbacks(previewHold);
                    previewHold = null;
                    if (galleryPosition == 0) resetGalleryDrag(0);
                    return true;
                default: return true;
            }
        });
    }

    private void buildHud() {
        hud = new FrameLayout(this);
        hud.setClickable(false);
        hud.setVisibility(View.GONE);
        root.addView(hud, new FrameLayout.LayoutParams(-1, -1));
    }

    private void ensureHudControls() {
        if (hudControlsBuilt) return;
        long started = SystemClock.elapsedRealtimeNanos();
        hudControlsBuilt = true;
        hudPhotoButton = hudControl("Photo\n" + photoMegapixels + " MP", "Choose photo quality", false, 0, () -> {
            PopupMenu menu = new PopupMenu(this, hudPhotoButton);
            for (int mp : new int[]{4, 12}) menu.getMenu().add(mp + " MP").setOnMenuItemClickListener(item -> {
                photoMegapixels = mp;
                getPreferences(0).edit().putInt("photo_mp", mp).apply();
                hudPhotoButton.setText("Photo\n" + mp + " MP");
                reopenForQuality();
                return true;
            });
            menu.show();
        });
        hudVideoButton = hudControl("Video\n" + videoHeight + "p", "Choose video quality", true, 0, () -> {
            PopupMenu menu = new PopupMenu(this, hudVideoButton);
            for (int height : new int[]{720, 1080}) menu.getMenu().add(height + "p").setOnMenuItemClickListener(item -> {
                videoHeight = height;
                getPreferences(0).edit().putInt("video_height", height).apply();
                hudVideoButton.setText("Video\n" + height + "p");
                reopenForQuality();
                return true;
            });
            menu.show();
        });
        hudCountButton = hudControl("Burst\n" + burstLength + " shots", "Choose capture count", false, 1,
                this::showHudCountMenu);
        hudIntervalButton = hudControl("Interval\n" + intervalMs + " ms", "Choose Interval mode spacing", false, 2, () -> {
            PopupMenu menu = new PopupMenu(this, hudIntervalButton);
            for (int ms : new int[]{250, 500, 1000, 2000}) menu.getMenu().add(ms + " ms").setOnMenuItemClickListener(item -> {
                int code = ms == 250 ? 1 : ms == 1000 ? 3 : ms == 2000 ? 4 : 2;
                intervalCode = QuickCamPolicy.normalizeSpacingCode(code);
                intervalMs = QuickCamPolicy.spacingMillis(intervalCode);
                getPreferences(0).edit().putInt("interval_code", code).apply();
                updateModeButton();
                return true;
            });
            menu.show();
        });
        hudGridButton = hudControl("Grid\nOff", "Toggle composition grid", true, 1, () -> {
            gridOn = !gridOn;
            gridView.setVisibility(gridOn ? View.VISIBLE : View.GONE);
            hudGridButton.setText(gridOn ? "Grid\nOn" : "Grid\nOff");
        });
        hudOpacityButton = hudControl("Opacity\n" + Math.round(ghostOpacity * 100) + "%",
                "Stop Motion overlay opacity. Slide up or down to adjust; tap to toggle", true, 1,
                () -> setGhostOpacity(ghostOpacity > 0f ? 0f : lastNonzeroGhostOpacity, true));
        installOpacityTouch();
        hudMotionButton = hudControl("Open\nProject", "Open current Stop Motion project", false, 1,
                this::showMotionPreview);
        hudNewProjectButton = hudControl("New\nProject", "Start a new Stop Motion project", false, 2,
                this::newStopMotionProject);
        hudCloseButton = hudControl("Close\nHUD", "Hide camera HUD", true, 2,
                () -> hud.setVisibility(View.GONE));
        updateHudForMode();
        android.util.Log.i(LOG_TAG, "hud_first_build_ms=" +
                elapsedMs(started, SystemClock.elapsedRealtimeNanos()));
    }

    private Button hudControl(String label, String description, boolean right, int row, Runnable action) {
        Button control = new Button(this);
        control.setText(label);
        control.setTextSize(12);
        control.setTextColor(Color.WHITE);
        control.setAllCaps(false);
        control.setGravity(Gravity.CENTER);
        control.setPadding(dp(3), dp(3), dp(3), dp(3));
        control.setMinWidth(0);
        control.setMinHeight(0);
        control.setContentDescription(description);
        GradientDrawable face = new GradientDrawable();
        face.setColor(0xFF30343A);
        face.setCornerRadius(dp(12));
        face.setStroke(dp(1), 0xFF737982);
        control.setBackground(face);
        control.setOnClickListener(view -> action.run());
        FrameLayout.LayoutParams position = new FrameLayout.LayoutParams(dp(86), dp(86),
                (right ? Gravity.END : Gravity.START) | Gravity.TOP);
        position.setMargins(right ? 0 : dp(12), dp(12 + row * 94), right ? dp(12) : 0, 0);
        hud.addView(control, position);
        return control;
    }

    private void showHudCountMenu() {
        PopupMenu menu = new PopupMenu(this, hudCountButton);
        int[] counts = captureMode == 4 ? new int[]{3, 7, 10, 20, 30} : new int[]{6, 10, 20, 30};
        for (int count : counts) {
            menu.getMenu().add(count + (captureMode == 4 ? " frames" : " shots"))
                    .setOnMenuItemClickListener(item -> { chooseBurstLength(count); return true; });
        }
        menu.show();
    }

    private void setGhostOpacity(float value, boolean persist) {
        ghostOpacity = Math.max(0f, Math.min(1f, value));
        if (ghostOpacity > 0.01f) lastNonzeroGhostOpacity = ghostOpacity;
        ghostImage.setAlpha(ghostOpacity);
        hudOpacityButton.setText(ghostOpacity < 0.01f ? "Opacity\nOff" :
                "Opacity\n" + Math.round(ghostOpacity * 100) + "%");
        hudOpacityButton.setContentDescription("Stop Motion overlay opacity " +
                Math.round(ghostOpacity * 100) + " percent. Slide up or down to adjust; tap to toggle");
        if (persist) getPreferences(0).edit().putFloat("ghost_opacity", ghostOpacity).apply();
    }

    private void installOpacityTouch() {
        hudOpacityButton.setOnTouchListener(new View.OnTouchListener() {
            private float startY, startOpacity;
            private boolean dragged;
            @Override public boolean onTouch(View view, MotionEvent event) {
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    startY = event.getRawY();
                    startOpacity = ghostOpacity;
                    dragged = false;
                    return true;
                }
                if (action == MotionEvent.ACTION_MOVE) {
                    float delta = startY - event.getRawY();
                    if (Math.abs(delta) > ViewConfiguration.get(QuickCamActivity.this).getScaledTouchSlop()) {
                        dragged = true;
                    }
                    if (dragged) setGhostOpacity(startOpacity + delta / dp(220), false);
                    return true;
                }
                if (action == MotionEvent.ACTION_UP) {
                    if (dragged) setGhostOpacity(ghostOpacity, true);
                    else view.performClick();
                    return true;
                }
                if (action == MotionEvent.ACTION_CANCEL && dragged) setGhostOpacity(ghostOpacity, true);
                return true;
            }
        });
    }

    private void updateHudForMode() {
        if (hudCountButton == null) return;
        boolean countMode = captureMode == 1 || captureMode == 2 || captureMode == 4;
        hudCountButton.setVisibility(countMode ? View.VISIBLE : View.GONE);
        hudIntervalButton.setVisibility(captureMode == 2 ? View.VISIBLE : View.GONE);
        hudMotionButton.setVisibility(captureMode == 3 ? View.VISIBLE : View.GONE);
        hudNewProjectButton.setVisibility(captureMode == 3 ? View.VISIBLE : View.GONE);
        hudOpacityButton.setVisibility(captureMode == 3 ? View.VISIBLE : View.GONE);
        hudGridButton.setVisibility(captureMode == 3 ? View.GONE : View.VISIBLE);
        if (captureMode == 1) hudCountButton.setText("Burst\n" + burstLength + " shots");
        else if (captureMode == 2) hudCountButton.setText("Count\n" + burstLength + " shots");
        else if (captureMode == 4) hudCountButton.setText("Merge\n" + mergedLength + " frames");
        hudCountButton.setContentDescription(captureMode == 4 ? "Choose merged frames" :
                captureMode == 2 ? "Choose Interval shot count. Currently " + burstLength +
                        " shots every " + intervalMs + " milliseconds; planned first-to-last span " +
                        QuickCamPolicy.plannedIntervalSpanMillis(intervalCode, burstLength) + " milliseconds" :
                        "Choose Burst shot count");
        updateIntervalPreview();
        FrameLayout.LayoutParams closePosition = (FrameLayout.LayoutParams) hudCloseButton.getLayoutParams();
        boolean single = captureMode == 0;
        closePosition.gravity = (single ? Gravity.START : Gravity.END) | Gravity.TOP;
        closePosition.setMargins(single ? dp(12) : 0, dp(single ? 106 : 200), single ? 0 : dp(12), 0);
        hudCloseButton.setLayoutParams(closePosition);
    }

    private void reopenForQuality() {
        cameraHandler.post(() -> {
            if (recording || preparingVideo || burstInFlight || intervalRemaining > 0) {
                say("Finish capture before changing quality");
                return;
            }
            closeCamera();
            openCamera();
        });
    }

    private void tapToFocus(float x, float y) {
        if (preview.getWidth() < 1 || preview.getHeight() < 1) return;
        float nx = Math.max(0f, Math.min(1f, x / preview.getWidth()));
        float ny = Math.max(0f, Math.min(1f, y / preview.getHeight()));
        View marker = new View(this);
        GradientDrawable ring = new GradientDrawable();
        ring.setShape(GradientDrawable.OVAL);
        ring.setColor(0x00000000);
        ring.setStroke(dp(2), 0xFFFFC107);
        marker.setBackground(ring);
        FrameLayout.LayoutParams position = new FrameLayout.LayoutParams(dp(48), dp(48));
        position.leftMargin = Math.max(0, Math.min(root.getWidth() - dp(48), Math.round(x) - dp(24)));
        position.topMargin = Math.max(0, Math.min(root.getHeight() - dp(48), Math.round(y) - dp(24)));
        root.addView(marker, position);
        marker.postDelayed(() -> root.removeView(marker), 850);
        int displayRotation = preview.getDisplay().getRotation() * 90;
        cameraHandler.post(() -> focusAt(nx, ny, displayRotation));
    }

    private void focusAt(float nx, float ny, int displayRotation) {
        if (camera == null || session == null || recording || preparingVideo || previewSurface == null) return;
        try {
            CameraCharacteristics info = manager.getCameraCharacteristics(cameraId);
            Integer count = info.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF);
            Rect area = info.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
            if (count == null || count == 0 || area == null) { say("Tap focus unavailable"); return; }
            int rotation = (sensorOrientation - displayRotation + 360) % 360;
            float sx = nx, sy = ny;
            if (rotation == 90) { sx = ny; sy = 1f - nx; }
            else if (rotation == 180) { sx = 1f - nx; sy = 1f - ny; }
            else if (rotation == 270) { sx = 1f - ny; sy = nx; }
            if (useFront) sx = 1f - sx;
            int width = Math.max(1, area.width() / 8), height = Math.max(1, area.height() / 8);
            int left = Math.max(area.left, Math.min(area.right - width,
                    area.left + Math.round(sx * area.width()) - width / 2));
            int top = Math.max(area.top, Math.min(area.bottom - height,
                    area.top + Math.round(sy * area.height()) - height / 2));
            focusRegion = new MeteringRectangle(left, top, width, height, MeteringRectangle.METERING_WEIGHT_MAX);
            CaptureRequest.Builder focus = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            focus.addTarget(previewSurface);
            focus.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO);
            focus.set(CaptureRequest.CONTROL_AF_REGIONS, new MeteringRectangle[]{focusRegion});
            focus.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START);
            session.capture(focus.build(), null, cameraHandler);
            CaptureRequest.Builder follow = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            follow.addTarget(previewSurface);
            follow.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            follow.set(CaptureRequest.CONTROL_AF_REGIONS, new MeteringRectangle[]{focusRegion});
            follow.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
            Integer aeCount = info.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE);
            if (aeCount != null && aeCount > 0) follow.set(CaptureRequest.CONTROL_AE_REGIONS,
                    new MeteringRectangle[]{focusRegion});
            session.setRepeatingRequest(follow.build(), null, cameraHandler);
        } catch (Exception error) { say("Tap focus failed"); }
    }

    private void showScopeMenu() {
        showScopeMenu(scopeButton);
    }

    private void showScopeMenu(View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenu().add("Now").setOnMenuItemClickListener(item -> { selectScope(0); return true; });
        menu.getMenu().add("Gallery").setOnMenuItemClickListener(item -> { selectScope(1); return true; });
        menu.getMenu().add("Kept").setOnMenuItemClickListener(item -> { selectScope(2); return true; });
        menu.getMenu().add("Back up Kept…").setOnMenuItemClickListener(item -> {
            chooseBackupDocument(false); return true;
        });
        menu.getMenu().add("Choose backup folder…").setOnMenuItemClickListener(item -> {
            chooseBackupFolder(); return true;
        });
        if (getPreferences(0).contains("backup_folder")) {
            menu.getMenu().add("Back up Kept to folder").setOnMenuItemClickListener(item -> {
                backupKeptToFolder(); return true;
            });
            menu.getMenu().add("Restore latest live video").setOnMenuItemClickListener(item -> {
                restoreLatestLiveVideo(); return true;
            });
            menu.getMenu().add("Disconnect backup folder").setOnMenuItemClickListener(item -> {
                disconnectBackupFolder(); return true;
            });
            menu.getMenu().add(getPreferences(0).getBoolean("live_video_backup", false)
                    ? "Live video backup: On" : "Live video backup: Off")
                    .setOnMenuItemClickListener(item -> {
                        boolean enabled = !getPreferences(0).getBoolean("live_video_backup", false);
                        getPreferences(0).edit().putBoolean("live_video_backup", enabled).apply();
                        say(enabled ? "Live video backup on" : "Live video backup off");
                        return true;
                    });
        }
        menu.getMenu().add("Restore backup…").setOnMenuItemClickListener(item -> {
            chooseBackupDocument(true); return true;
        });
        menu.show();
    }

    private void showFilterMenu() {
        showFilterMenu(filterButton);
    }

    private void showFilterMenu(View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor);
        for (int filter = 0; filter < FILTER_NAMES.length; filter++) {
            final int selected = filter;
            String label = FILTER_NAMES[filter];
            menu.getMenu().add(label).setOnMenuItemClickListener(item -> {
                if (selected == mediaFilter) return true;
                long started = SystemClock.elapsedRealtimeNanos();
                mediaFilter = selected;
                filterButton.setText(label + " ▾");
                filterButton.setContentDescription("Showing " + label + " items. Choose roll filter");
                if (expandedFilter != null) expandedFilter.setText(label + " ▾");
                renderShotStrip();
                android.util.Log.i(LOG_TAG, "filter_render_ms=" +
                        elapsedMs(started, SystemClock.elapsedRealtimeNanos())
                        + " filter_tiles=" + shotTiles.size());
                return true;
            });
        }
        menu.show();
    }

    private void selectScope(int scope) {
        if (scope == scopeMode) return;
        long started = SystemClock.elapsedRealtimeNanos();
        galleryScopeStartedNs = scope == 1 ? started : 0;
        galleryReadyRevision++;
        galleryReadyArmed = false;
        galleryReadyReported = false;
        scopeMode = scope;
        String label = new String[]{"Now", "Gallery", "Kept"}[scope];
        scopeButton.setText(label + " ▾");
        scopeButton.setContentDescription(label + " roll. Choose Now, Gallery or Kept");
        if (expandedScope != null) expandedScope.setText(label + " ▾");
        renderShotStrip();
        maybeReportGalleryReady();
        android.util.Log.i(LOG_TAG, "scope_render_ms=" +
                elapsedMs(started, SystemClock.elapsedRealtimeNanos())
                + " scope_tiles=" + shotTiles.size());
        root.postDelayed(this::prewarmExpandedGallery, 120);
        if (scope == 1 && !galleryLoaded && !galleryLoading) {
            galleryLoading = true;
            reviewLoads.execute(this::loadRecentShots);
        }
        if (scope == 2) reviewLoads.execute(this::loadKeptShots);
    }

    private void updateSwitchButton() {
        switchButton.setText(useFront ? "Switch\nto Rear" : "Switch\nto Face");
        switchButton.setContentDescription(useFront ? "Switch to rear camera" : "Switch to face camera");
    }

    private QuickCamIcon icon(Button button, QuickCamIcon.Shape shape) {
        QuickCamIcon drawable = new QuickCamIcon(shape);
        drawable.setBounds(0, 0, dp(22), dp(22));
        button.setCompoundDrawables(null, drawable, null, null);
        button.setCompoundDrawablePadding(dp(2));
        return drawable;
    }

    private void captureShutter() {
        cameraHandler.post(() -> {
            if (captureMode == 1 || captureMode == 4) takeBurst(captureMode == 4);
            else if (captureMode == 2) {
                if (intervalRemaining > 0) {
                    intervalRemaining = 0;
                    intervalTicket++;
                    showInterval(false);
                    say("Interval stopped");
                } else startInterval();
            } else takePhoto();
        });
    }

    private void toggleBurstMode() {
        if (longPressTriggered) { longPressTriggered = false; return; }
        int previous = captureMode;
        captureMode = QuickCamPolicy.nextCaptureMode(captureMode);
        if (previous == 3 && captureMode != 3) {
            activeStopMotionId = null;
            synchronized (stopMotionUris) { stopMotionUris.clear(); }
        }
        updateModeButton();
    }

    private void updateModeButton() {
        long intervalSpan = QuickCamPolicy.plannedIntervalSpanMillis(intervalCode, burstLength);
        String label = captureMode == 1 ? "Burst " + burstLength : captureMode == 2 ?
                "Interval " + burstLength + "\n" + intervalMs + "ms · " + shortIntervalSpan(intervalSpan) :
                captureMode == 3 ? "Stop Motion" :
                captureMode == 4 ? "Merged " + mergedLength : "Single Shot";
        modeButton.setText(label);
        modeButton.setTextSize(captureMode == 2 ? 12 : 14);
        modeButton.setContentDescription(captureMode == 2 ?
                "Interval mode. " + burstLength + " shots every " + intervalMs +
                        " milliseconds; planned first-to-last span " + intervalSpan +
                        " milliseconds. Tap for next mode. Hold and slide up to choose 6, 10, 20, or 30 shots" :
                (captureMode == 4 ? "Merged Burst " + mergedLength : label.replace('\n', ' ')) +
                        " mode. Tap for next mode. Hold and slide up to choose " +
                        (captureMode == 4 ? "3, 7, 10, 20, or 30 frames" : "6, 10, 20, or 30 shots"));
        icon(modeButton, captureMode == 1 || captureMode == 2 || captureMode == 4 ?
                QuickCamIcon.Shape.SIX_CAMERAS : QuickCamIcon.Shape.CAMERA);
        photoButton.setContentDescription(captureMode == 1 ? "Take " + burstLength + " photos quickly" :
                captureMode == 2 ? "Take " + burstLength + " photos " + intervalMs +
                        " milliseconds apart; planned first-to-last span " + intervalSpan + " milliseconds" :
                captureMode == 3 ? "Take a stop motion frame" :
                captureMode == 4 ? "Take " + mergedLength + " frames and save one merged image" : "Take a photo");
        updateHudForMode();
        if (captureMode == 3) refreshGhost();
        else hideGhost();
    }

    private void updateIntervalPreview() {
        if (hudIntervalButton == null) return;
        long span = QuickCamPolicy.plannedIntervalSpanMillis(intervalCode, burstLength);
        hudIntervalButton.setText("Interval\n" + intervalMs + " ms\n" + shortIntervalSpan(span) + " span");
        hudIntervalButton.setContentDescription("Interval spacing " + intervalMs + " milliseconds. " +
                burstLength + " shots; planned first-to-last span " + span +
                " milliseconds. Tap to choose spacing");
    }

    private static String shortIntervalSpan(long millis) {
        if (millis < 0) return "open";
        long seconds = millis / 1000;
        int hundredths = (int) ((millis % 1000) / 10);
        if (hundredths == 0) return seconds + "s";
        if (hundredths % 10 == 0) return seconds + "." + hundredths / 10 + "s";
        return seconds + "." + (hundredths < 10 ? "0" : "") + hundredths + "s";
    }

    private void chooseBurstLength(int count) {
        if (captureMode == 4) {
            mergedLength = QuickCamPolicy.normalizeMergedCount(count);
            getPreferences(0).edit().putInt("merged_length", mergedLength).apply();
        } else {
            burstLength = QuickCamPolicy.normalizeBurstCount(count);
            getPreferences(0).edit().putInt("burst_length", burstLength).apply();
            if (captureMode != 2) captureMode = 1;
        }
        updateModeButton();
        longPressTriggered = false;
        if (burstChoices != null) burstChoices.dismiss();
    }

    private void installBurstChooser() {
        modeButton.setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    longPressTriggered = false;
                    modeButton.postDelayed(() -> {
                        if (modeButton.isPressed() && modeButton.isEnabled()) {
                            longPressTriggered = true;
                            showBurstChoices();
                        }
                    }, ViewConfiguration.getLongPressTimeout());
                    return false;
                case MotionEvent.ACTION_MOVE:
                    if (burstChoices != null && burstChoices.isShowing()) {
                        highlightBurstChoice(event.getRawY());
                        return true;
                    }
                    return false;
                case MotionEvent.ACTION_UP:
                    if (burstChoices != null && burstChoices.isShowing()) {
                        highlightBurstChoice(event.getRawY());
                        if (burstChoiceIndex >= 0 && displayedCounts != null) chooseBurstLength(displayedCounts[burstChoiceIndex]);
                        return true;
                    }
                    return false;
                case MotionEvent.ACTION_CANCEL:
                    if (burstChoices != null) burstChoices.dismiss();
                    return false;
                default: return false;
            }
        });
    }

    private void showBurstChoices() {
        if (burstChoices != null && burstChoices.isShowing()) return;
        LinearLayout choices = new LinearLayout(this);
        choices.setOrientation(LinearLayout.VERTICAL);
        choices.setBackgroundColor(0xFF222222);
        displayedCounts = captureMode == 4 ? new int[]{30, 20, 10, 7, 3} : new int[]{30, 20, 10, 6};
        for (int count : displayedCounts) {
            Button choice = new Button(this);
            choice.setAllCaps(false);
            choice.setText(count + (captureMode == 4 ? " frames" : " shots"));
            choice.setContentDescription("Choose " + count + (captureMode == 4 ? " merged frames" : " burst photos"));
            choice.setOnClickListener(v -> chooseBurstLength(count));
            choices.addView(choice, new LinearLayout.LayoutParams(dp(120), dp(52)));
        }
        int popupHeight = dp(52 * displayedCounts.length);
        burstChoices = new PopupWindow(choices, dp(120), popupHeight, false);
        burstChoices.setOutsideTouchable(true);
        burstChoices.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0xFF222222));
        burstChoices.setOnDismissListener(() -> { burstChoices = null; burstChoiceIndex = -1; });
        int[] position = new int[2];
        modeButton.getLocationOnScreen(position);
        burstChoices.showAtLocation(root, Gravity.NO_GRAVITY, position[0], Math.max(0, position[1] - popupHeight));
    }

    private void highlightBurstChoice(float rawY) {
        if (burstChoices == null) return;
        LinearLayout choices = (LinearLayout) burstChoices.getContentView();
        int[] position = new int[2];
        choices.getLocationOnScreen(position);
        int index = (int) ((rawY - position[1]) / dp(52));
        burstChoiceIndex = rawY >= position[1] && index >= 0 && index < displayedCounts.length ? index : -1;
        for (int i = 0; i < displayedCounts.length; i++) choices.getChildAt(i).setBackgroundColor(
                i == burstChoiceIndex ? 0xFF476B8A : 0xFF333333);
    }

    private Button button(String label, String description, LinearLayout parent, Runnable action) {
        Button b = new Button(this);
        b.setText(label);
        b.setContentDescription(description);
        b.setAllCaps(false);
        b.setMinHeight(dp(56));
        b.setOnClickListener(v -> action.run());
        parent.addView(b, new LinearLayout.LayoutParams(0, dp(64), 1));
        return b;
    }

    private void openCamera() {
        if (!active || camera != null || !preview.isAvailable() || !hasPermission(Manifest.permission.CAMERA)) return;
        cameraId = useFront && frontId != null ? frontId : rearId;
        if (cameraId == null) { say("No usable camera found"); return; }
        final int generation = ++cameraGeneration;
        cameraOpenStartedNs = SystemClock.elapsedRealtimeNanos();
        try {
            CameraCharacteristics info = manager.getCameraCharacteristics(cameraId);
            Integer angle = info.get(CameraCharacteristics.SENSOR_ORIENTATION);
            sensorOrientation = angle == null ? 0 : angle;
            StreamConfigurationMap map = info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            if (map == null) throw new IllegalStateException("Camera has no output sizes");
            videoSize = chooseVideoSize(map.getOutputSizes(MediaRecorder.class), videoHeight);
            photoSize = choosePhotoSize(map.getOutputSizes(android.graphics.ImageFormat.JPEG), videoSize,
                    photoMegapixels * 1_000_000L);
            previewSize = choosePreviewSize(map.getOutputSizes(SurfaceTexture.class), videoSize);
            runOnUiThread(() -> { configurePreviewTransform(); updateCapacityEstimate(); });
            imageReader = ImageReader.newInstance(photoSize.getWidth(), photoSize.getHeight(),
                    android.graphics.ImageFormat.JPEG, QuickCamPolicy.maxBurstCount() + 2);
            imageReader.setOnImageAvailableListener(this::onImageAvailable, cameraHandler);
            if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                closeCamera();
                return;
            }
            manager.openCamera(cameraId, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice opened) {
                    if (!active || generation != cameraGeneration) { opened.close(); return; }
                    android.util.Log.i(LOG_TAG, "camera_device_open_ms=" +
                            elapsedMs(cameraOpenStartedNs, SystemClock.elapsedRealtimeNanos()));
                    camera = opened;
                    createPreviewSession();
                }
                @Override public void onDisconnected(CameraDevice opened) {
                    opened.close();
                    if (generation == cameraGeneration) { closeCamera(); say("Camera disconnected"); }
                }
                @Override public void onError(CameraDevice opened, int error) {
                    opened.close();
                    if (generation == cameraGeneration) { closeCamera(); say("Camera error " + error); }
                }
            }, cameraHandler);
        } catch (SecurityException e) {
            closeCamera();
            say("Camera permission was revoked");
        } catch (Exception e) {
            closeCamera();
            say("Cannot open camera: " + e.getMessage());
        }
    }

    private void createPreviewSession() {
        if (camera == null || !preview.isAvailable() || imageReader == null) return;
        try {
            if (session != null) { session.close(); session = null; }
            if (previewSurface != null) previewSurface.release();
            SurfaceTexture texture = preview.getSurfaceTexture();
            if (texture == null) return;
            texture.setDefaultBufferSize(previewSize.getWidth(), previewSize.getHeight());
            previewSurface = new Surface(texture);
            final CameraDevice owner = camera;
            final Surface output = previewSurface;
            camera.createCaptureSession(Arrays.asList(output, imageReader.getSurface()),
                    new CameraCaptureSession.StateCallback() {
                        @Override public void onConfigured(CameraCaptureSession ready) {
                            if (camera != owner) { ready.close(); return; }
                            android.util.Log.i(LOG_TAG, "camera_session_configured_ms=" +
                                    elapsedMs(cameraOpenStartedNs, SystemClock.elapsedRealtimeNanos()));
                            session = ready;
                            try {
                                CaptureRequest.Builder request = owner.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                                request.addTarget(output);
                                request.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
                                request.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
                                ready.setRepeatingRequest(request.build(), null, cameraHandler);
                                firstPreviewPending = true;
                                say("Ready");
                            } catch (CameraAccessException e) { say("Preview failed: " + e.getMessage()); }
                        }
                        @Override public void onConfigureFailed(CameraCaptureSession failed) {
                            failed.close();
                            say("Camera preview could not start");
                        }
                    }, cameraHandler);
        } catch (Exception e) { say("Preview failed: " + e.getMessage()); }
    }

    private void closeCamera() {
        ++cameraGeneration;
        focusRegion = null;
        boolean intervalWasActive = intervalRemaining > 0;
        intervalRemaining = 0;
        intervalTicket++;
        if (intervalWasActive) showInterval(false);
        if (recorder != null) finishVideo(false);
        firstPreviewPending = false;
        burstInFlight = false;
        mergedBurstInFlight = false;
        mergedBurstJpegs.clear();
        singleInFlight = false;
        singleTicket++;
        showBurst(false);
        if (session != null) { session.close(); session = null; }
        if (camera != null) { camera.close(); camera = null; }
        if (imageReader != null) { imageReader.close(); imageReader = null; }
        if (previewSurface != null) { previewSurface.release(); previewSurface = null; }
    }

    private void takePhoto() {
        if (session == null || imageReader == null || recording || preparingVideo || burstInFlight || singleInFlight) return;
        try {
            CaptureRequest.Builder request = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
            configureStill(request);
            singleInFlight = true;
            singleCaptureMode = captureMode;
            if (singleCaptureMode == 3) {
                if (activeStopMotionId == null) activeStopMotionId = java.util.UUID.randomUUID().toString();
                singleProjectId = activeStopMotionId;
            } else singleProjectId = singleCaptureMode == 2 ? intervalProjectId : null;
            singleStartedNs = SystemClock.elapsedRealtimeNanos();
            final long captureStartedNs = singleStartedNs;
            final int ticket = ++singleTicket;
            session.capture(request.build(), new CameraCaptureSession.CaptureCallback() {
                @Override public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest r,
                        android.hardware.camera2.TotalCaptureResult result) {
                    android.util.Log.i(LOG_TAG, "photo_capture_callback_ms=" +
                            elapsedMs(captureStartedNs, SystemClock.elapsedRealtimeNanos()));
                }
                @Override public void onCaptureFailed(CameraCaptureSession s, CaptureRequest r,
                        android.hardware.camera2.CaptureFailure failure) {
                    singleInFlight = false;
                    if (intervalRemaining > 0) {
                        intervalRemaining = 0;
                        intervalTicket++;
                        showInterval(false);
                    }
                    say("Photo capture failed");
                }
            }, cameraHandler);
            cameraHandler.postDelayed(() -> { if (singleInFlight && ticket == singleTicket) {
                singleInFlight = false;
                if (intervalRemaining > 0) {
                    intervalRemaining = 0;
                    intervalTicket++;
                    showInterval(false);
                }
                say("Photo capture timed out");
            } }, 5000);
        } catch (Exception e) {
            singleInFlight = false;
            if (intervalRemaining > 0) {
                intervalRemaining = 0;
                intervalTicket++;
                showInterval(false);
            }
            say("Photo failed: " + e.getMessage());
        }
    }

    private void startInterval() {
        if (session == null || recording || preparingVideo || burstInFlight || singleInFlight ||
                pendingSaves.get() > 0) return;
        long free = new StatFs(getFilesDir().getPath()).getAvailableBytes();
        if (free < (100L + 6L * burstLength) * 1024 * 1024) {
            say("Free more storage before interval capture");
            return;
        }
        intervalRemaining = burstLength;
        intervalProjectId = java.util.UUID.randomUUID().toString();
        int ticket = ++intervalTicket;
        showInterval(true);
        say("Taking " + burstLength + " spaced shots…");
        takePhoto();
        if (!singleInFlight && intervalTicket == ticket) {
            intervalRemaining = 0;
            showInterval(false);
        }
    }

    private void showInterval(boolean on) {
        runOnUiThread(() -> {
            photoButton.setText(on ? "Stop" : "Take Photo");
            photoButton.setContentDescription(on ? "Stop interval capture" : "Capture photo or selected mode");
            modeButton.setEnabled(!on);
            videoButton.setEnabled(!on);
            switchButton.setEnabled(!on && frontId != null && rearId != null);
            if (on) hud.setVisibility(View.GONE);
            if (!on) updateModeButton();
            updateCompactCaptureControls();
        });
    }

    private void hideGhost() {
        ghostRevision++;
        ghostImage.setVisibility(View.GONE);
        ghostImage.setImageDrawable(null);
    }

    private void refreshGhost() {
        Uri target;
        synchronized (stopMotionUris) {
            target = stopMotionUris.isEmpty() ? null : stopMotionUris.get(stopMotionUris.size() - 1);
        }
        if (captureMode != 3 || target == null) { hideGhost(); return; }
        final int revision = ++ghostRevision;
        reviewLoads.execute(() -> {
            Bitmap bitmap = decode(target, 700);
            if (bitmap != null && !destroyed) runOnUiThread(() -> {
                Uri newest;
                synchronized (stopMotionUris) {
                    newest = stopMotionUris.isEmpty() ? null : stopMotionUris.get(stopMotionUris.size() - 1);
                }
                if (revision == ghostRevision && captureMode == 3 && target.equals(newest)) {
                    ghostImage.setImageBitmap(bitmap);
                    ghostImage.setVisibility(View.VISIBLE);
                }
            });
        });
    }

    private void showMotionPreview() {
        if (activeStopMotionId == null || projects.get(activeStopMotionId) == null) {
            say("Take a Stop Motion frame first");
            return;
        }
        openProjectEditor(activeStopMotionId);
    }

    private void newStopMotionProject() {
        if (singleInFlight || pendingSaves.get() > 0) { say("Finish saving this frame first"); return; }
        activeStopMotionId = null;
        synchronized (stopMotionUris) { stopMotionUris.clear(); }
        hideGhost();
        hud.setVisibility(View.GONE);
        say("New Stop Motion project ready");
    }

    private void saveMergedBurst(ArrayList<byte[]> jpegs, long startedNs) {
        if (jpegs.isEmpty()) { say("Merged burst produced no photo"); return; }
        try {
            if (jpegs.size() == 1) throw new IllegalStateException("Only one frame arrived");
            PhotoTools.StackAccumulator stack = null;
            int width = 0, height = 0;
            for (byte[] jpeg : jpegs) {
                Bitmap image = decodeJpeg(jpeg, 2000);
                if (image == null) throw new IllegalStateException("A merged frame is unavailable");
                if (stack == null) { width = image.getWidth(); height = image.getHeight(); }
                else if (image.getWidth() != width || image.getHeight() != height) {
                    Bitmap scaled = Bitmap.createScaledBitmap(image, width, height, true);
                    image.recycle();
                    image = scaled;
                }
                PhotoTools.Frame frame = toFrame(image);
                if (stack == null) stack = new PhotoTools.StackAccumulator(frame);
                else stack.add(frame);
                image.recycle();
            }
            Bitmap merged = fromFrame(stack.finish());
            saveDerived(merged, "STACK_");
            merged.recycle();
        } catch (Exception error) {
            savePhoto(jpegs.get(0), startedNs, false, false, false, null, QuickCamProjects.UNCLASSIFIED);
            say("Merge failed; saved the first shot");
        }
    }

    private Bitmap decodeJpeg(byte[] jpeg, int maxDimension) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, bounds);
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = 1;
        while (Math.max(bounds.outWidth, bounds.outHeight) / options.inSampleSize > maxDimension) {
            options.inSampleSize *= 2;
        }
        Bitmap image = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, options);
        return orientBitmap(image, new ByteArrayInputStream(jpeg));
    }

    private PhotoTools.Frame toFrame(Bitmap bitmap) {
        int[] pixels = new int[bitmap.getWidth() * bitmap.getHeight()];
        bitmap.getPixels(pixels, 0, bitmap.getWidth(), 0, 0, bitmap.getWidth(), bitmap.getHeight());
        return new PhotoTools.Frame(bitmap.getWidth(), bitmap.getHeight(), pixels);
    }

    private Bitmap fromFrame(PhotoTools.Frame frame) {
        return Bitmap.createBitmap(frame.pixels, frame.width, frame.height, Bitmap.Config.ARGB_8888);
    }

    private void saveDerived(Bitmap bitmap, String prefix) {
        Uri uri = null;
        try {
            uri = newMedia("image/jpeg", prefix, ".jpg", MediaStore.Images.Media.EXTERNAL_CONTENT_URI);
            try (OutputStream output = getContentResolver().openOutputStream(uri)) {
                if (output == null || !bitmap.compress(Bitmap.CompressFormat.JPEG, 92, output)) {
                    throw new IllegalStateException("Could not encode image");
                }
            }
            publishMedia(uri);
            if ("STACK_".equals(prefix)) try { projects.markPhoto(uri, QuickCamProjects.MERGED); }
            catch (Exception error) { android.util.Log.w(LOG_TAG, "Merged mode tag unavailable", error); }
            Uri saved = uri;
            runOnUiThread(() -> {
                addShot(saved, "STACK_".equals(prefix) ? QuickCamProjects.MERGED : QuickCamProjects.UNCLASSIFIED);
                say("Photo saved"); updateCapacityEstimate();
            });
        } catch (Exception error) {
            if (uri != null) getContentResolver().delete(uri, null, null);
            say("Could not save image: " + error.getMessage());
        }
    }

    private void takeBurst(boolean merged) {
        if (session == null || imageReader == null || recording || preparingVideo || burstInFlight || singleInFlight) return;
        if (pendingSaves.get() > 0) { say("Finishing previous shots…"); return; }
        // Keep room for the requested JPEGs and a usable margin on nearly full phones.
        long free = new StatFs(getFilesDir().getPath()).getAvailableBytes();
        final int count = merged ? mergedLength : burstLength;
        if (free < (100L + (merged ? 0L : 6L * count)) * 1024 * 1024) {
            say("Free more storage before capture");
            return;
        }
        try {
            List<CaptureRequest> shots = new ArrayList<>();
            int[] schedule = merged ? QuickCamPolicy.mergedSchedule(count) : QuickCamPolicy.burstSchedule(count);
            for (int i : schedule) {
                CaptureRequest.Builder request = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
                configureStill(request);
                shots.add(request.build());
            }
            burstInFlight = true;
            mergedBurstInFlight = merged;
            burstProjectId = merged ? null : java.util.UUID.randomUUID().toString();
            mergedBurstJpegs.clear();
            burstSequenceDone = false;
            burstExpected = count;
            burstReceived = 0;
            burstStartedNs = SystemClock.elapsedRealtimeNanos();
            showBurst(true);
            say(merged ? "Capturing " + count + " frames for one photo…" : "Capturing " + count + " shots…");
            final long[] firstSensorStartedNs = {0};
            final int[] sensorStartedCount = {0};
            session.captureBurst(shots, new CameraCaptureSession.CaptureCallback() {
                @Override public void onCaptureStarted(CameraCaptureSession s, CaptureRequest r,
                        long sensorStartedNs, long frameNumber) {
                    if (firstSensorStartedNs[0] == 0) firstSensorStartedNs[0] = sensorStartedNs;
                    int frame = ++sensorStartedCount[0];
                    android.util.Log.i(LOG_TAG, "burst_sensor_frame_" + frame + "_us=" +
                            (sensorStartedNs - firstSensorStartedNs[0]) / 1000);
                }
                @Override public void onCaptureSequenceCompleted(CameraCaptureSession s, int sequenceId, long frameNumber) {
                    burstSequenceDone = true;
                    maybeFinishBurst();
                    cameraHandler.postDelayed(() -> {
                        if (burstInFlight) {
                            boolean wasMerged = mergedBurstInFlight;
                            ArrayList<byte[]> partial = new ArrayList<>(mergedBurstJpegs);
                            burstInFlight = false;
                            mergedBurstInFlight = false;
                            mergedBurstJpegs.clear();
                            showBurst(false);
                            if (wasMerged) {
                                say("Finishing merged photo…");
                                queueMergedSave(partial, burstStartedNs);
                            } else say("Burst ended with " + burstReceived + " of " + count + " shots");
                        }
                    }, 5000);
                }
                @Override public void onCaptureSequenceAborted(CameraCaptureSession s, int sequenceId) {
                    boolean wasMerged = mergedBurstInFlight;
                    burstInFlight = false;
                    mergedBurstInFlight = false;
                    mergedBurstJpegs.clear();
                    showBurst(false);
                    say(wasMerged ? "Merged burst interrupted" : "Burst interrupted; captured shots are kept");
                    if (wasMerged) { closeCamera(); openCamera(); }
                }
                @Override public void onCaptureFailed(CameraCaptureSession s, CaptureRequest r,
                        android.hardware.camera2.CaptureFailure failure) {
                    burstExpected--;
                    say("One burst shot failed");
                    maybeFinishBurst();
                }
            }, cameraHandler);
        } catch (Exception e) {
            burstInFlight = false;
            mergedBurstInFlight = false;
            mergedBurstJpegs.clear();
            showBurst(false);
            say("Burst failed: " + e.getMessage());
        }
    }

    private void maybeFinishBurst() {
        if (burstInFlight && burstSequenceDone && burstReceived >= burstExpected) {
            boolean wasMerged = mergedBurstInFlight;
            ArrayList<byte[]> captured = wasMerged ? new ArrayList<>(mergedBurstJpegs) : null;
            burstInFlight = false;
            mergedBurstInFlight = false;
            mergedBurstJpegs.clear();
            showBurst(false);
            if (wasMerged) {
                say("Combining " + captured.size() + " frames…");
                queueMergedSave(captured, burstStartedNs);
            } else say("Review the shots below");
        }
    }

    private void queueMergedSave(ArrayList<byte[]> captured, long startedNs) {
        pendingSaves.incrementAndGet();
        saves.execute(() -> {
            try { saveMergedBurst(captured, startedNs); }
            finally { pendingSaves.decrementAndGet(); }
        });
    }

    private void configureStill(CaptureRequest.Builder request) {
        request.addTarget(imageReader.getSurface());
        request.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
        if (focusRegion != null) request.set(CaptureRequest.CONTROL_AF_REGIONS, new MeteringRectangle[]{focusRegion});
        request.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
        request.set(CaptureRequest.JPEG_ORIENTATION, outputOrientation());
    }

    private void onImageAvailable(ImageReader reader) {
        Image image = null;
        try {
            image = reader.acquireNextImage();
            if (image == null) return;
            ByteBuffer buffer = image.getPlanes()[0].getBuffer();
            byte[] jpeg = new byte[buffer.remaining()];
            buffer.get(jpeg);
            boolean fromBurst = burstInFlight;
            boolean fromMergedBurst = fromBurst && mergedBurstInFlight;
            boolean fromInterval = !fromBurst && intervalRemaining > 0;
            boolean fromStopMotion = !fromBurst && singleInFlight && singleCaptureMode == 3;
            String projectId = fromBurst && !fromMergedBurst ? burstProjectId :
                    (fromInterval || fromStopMotion ? singleProjectId : null);
            String modeKind = fromBurst && !fromMergedBurst ? QuickCamProjects.BURST :
                    fromInterval ? QuickCamProjects.INTERVAL :
                    fromStopMotion ? QuickCamProjects.STOP_MOTION : QuickCamProjects.SINGLE;
            long startedNs = fromBurst ? burstStartedNs : singleStartedNs;
            if (singleInFlight) singleInFlight = false;
            else if (burstInFlight) burstReceived++;
            if (fromInterval) {
                intervalRemaining--;
                if (intervalRemaining == 0) {
                    showInterval(false);
                    say("Review the spaced shots below");
                } else {
                    int ticket = intervalTicket;
                    cameraHandler.postDelayed(() -> {
                        if (active && ticket == intervalTicket && intervalRemaining > 0) takePhoto();
                    }, intervalMs);
                }
            }
            android.util.Log.i(LOG_TAG, (fromBurst ? "burst_frame_" + burstReceived : "photo_image")
                    + "_ms=" + elapsedMs(startedNs, SystemClock.elapsedRealtimeNanos()));
            if (fromMergedBurst) {
                mergedBurstJpegs.add(jpeg);
                maybeFinishBurst();
                return;
            }
            if (fromBurst) maybeFinishBurst();
            pendingSaves.incrementAndGet();
            saves.execute(() -> {
                try { savePhoto(jpeg, startedNs, fromBurst, fromInterval, fromStopMotion, projectId, modeKind); }
                finally { pendingSaves.decrementAndGet(); }
            });
        } catch (Exception e) {
            say("Could not read captured photo: " + e.getMessage());
        } finally {
            if (image != null) image.close();
        }
    }

    private void savePhoto(byte[] jpeg, long startedNs, boolean fromBurst, boolean fromInterval,
            boolean fromStopMotion, String projectId, String modeKind) {
        Uri uri = null;
        try {
            long saveStartedNs = SystemClock.elapsedRealtimeNanos();
            uri = newMedia("image/jpeg", "IMG_", ".jpg", MediaStore.Images.Media.EXTERNAL_CONTENT_URI);
            long mediaCreatedNs = SystemClock.elapsedRealtimeNanos();
            try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                if (out == null) throw new IllegalStateException("Storage is unavailable");
                out.write(jpeg);
            }
            long bytesWrittenNs = SystemClock.elapsedRealtimeNanos();
            publishMedia(uri);
            long publishedNs = SystemClock.elapsedRealtimeNanos();
            QuickCamProjects.Project grouped = null;
            if (projectId != null) {
                try { grouped = projects.append(projectId, modeKind, uri); }
                catch (Exception error) { android.util.Log.e(LOG_TAG, "Project grouping failed; saved photo remains available", error); }
            } else if (QuickCamProjects.SINGLE.equals(modeKind)) {
                try { projects.markPhoto(uri, modeKind); }
                catch (Exception error) { android.util.Log.w(LOG_TAG, "Single Shot mode tag unavailable", error); }
            }
            if (fromStopMotion) synchronized (stopMotionUris) { stopMotionUris.add(uri); }
            rememberJpegSize(jpeg.length);
            android.util.Log.i(LOG_TAG, "photo_save_create_ms=" + elapsedMs(saveStartedNs, mediaCreatedNs)
                    + " photo_save_write_ms=" + elapsedMs(mediaCreatedNs, bytesWrittenNs)
                    + " photo_save_publish_ms=" + elapsedMs(bytesWrittenNs, publishedNs)
                    + " photo_save_bookkeeping_ms=" +
                    elapsedMs(publishedNs, SystemClock.elapsedRealtimeNanos()));
            android.util.Log.i(LOG_TAG, (fromBurst ? "burst" : "photo") + "_saved_ms=" +
                    elapsedMs(startedNs, SystemClock.elapsedRealtimeNanos()));
            Uri saved = uri;
            QuickCamProjects.Project savedGroup = grouped;
            runOnUiThread(() -> {
                say("Photo saved");
                if (savedGroup == null) addShot(saved, modeKind);
                else upsertProject(savedGroup, true);
                if (fromStopMotion && captureMode == 3) refreshGhost();
                updateCapacityEstimate();
            });
        } catch (Exception e) {
            if (uri != null) getContentResolver().delete(uri, null, null);
            say("Photo was not saved: " + e.getMessage());
        }
    }

    private void toggleVideo() {
        cameraHandler.post(() -> {
            if (recording || preparingVideo) {
                finishVideo(true);
                createPreviewSession();
            } else {
                QuickCamPolicy.VideoStart decision = QuickCamPolicy.videoStart(
                        hasPermission(Manifest.permission.RECORD_AUDIO), microphonePromptSeen);
                if (decision == QuickCamPolicy.VideoStart.REQUEST_MICROPHONE) {
                    microphonePromptSeen = true;
                    getPreferences(0).edit().putBoolean("microphone_prompt_seen", true).apply();
                    runOnUiThread(() -> requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, AUDIO_PERMISSION));
                } else startVideo();
            }
        });
    }

    private void toggleRecordingPause() {
        cameraHandler.post(() -> {
            if (!recording || recorder == null) return;
            try {
                if (recordingPaused) {
                    recorder.resume();
                    recordingPaused = false;
                    say("Recording video");
                } else {
                    recorder.pause();
                    recordingPaused = true;
                    say("Video paused");
                }
                showRecording(true);
            } catch (RuntimeException error) {
                say("Could not change video pause state");
            }
        });
    }

    private void startVideo() {
        if (camera == null || session == null || burstInFlight || intervalRemaining > 0 ||
                pendingSaves.get() > 0 || recording || preparingVideo) return;
        preparingVideo = true;
        videoStartedNs = SystemClock.elapsedRealtimeNanos();
        try {
            String backupFolder = getPreferences(0).getString("backup_folder", null);
            File liveFirstFile = null;
            boolean live = !secureLaunch && backupFolder != null &&
                    getPreferences(0).getBoolean("live_video_backup", false) &&
                    new StatFs(getFilesDir().getPath()).getAvailableBytes() > 256L * 1024 * 1024;
            if (live) {
                liveOrientation = outputOrientation();
                liveTree = Uri.parse(backupFolder);
                liveSession = QuickCamLiveSegments.create(getFilesDir(), liveOrientation);
                liveUsedIndex = 0;
                liveNextPrepared = false;
                liveFirstFile = liveSession.reserveNext();
            } else {
                videoUri = newMedia("video/mp4", "VID_", ".mp4",
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI);
                videoFile = getContentResolver().openFileDescriptor(videoUri, "w");
                if (videoFile == null) throw new IllegalStateException("Storage is unavailable");
            }
            recorder = new MediaRecorder();
            boolean sound = hasPermission(Manifest.permission.RECORD_AUDIO);
            if (sound) recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
            recorder.setVideoSize(videoSize.getWidth(), videoSize.getHeight());
            recorder.setVideoFrameRate(30);
            recorder.setVideoEncodingBitRate(videoHeight == 720 ? 4_000_000 : 8_000_000);
            if (sound) {
                recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
                recorder.setAudioEncodingBitRate(128_000);
                recorder.setAudioSamplingRate(44_100);
            }
            recorder.setOrientationHint(live ? liveOrientation : outputOrientation());
            if (live) {
                recorder.setMaxFileSize(8L * 1024 * 1024);
                recorder.setOnInfoListener(this::handleLiveVideoInfo);
                recorder.setOutputFile(liveFirstFile);
            } else recorder.setOutputFile(videoFile.getFileDescriptor());
            recorder.prepare();
            if (session != null) { session.close(); session = null; }
            final CameraDevice owner = camera;
            final Surface recordSurface = recorder.getSurface();
            camera.createCaptureSession(Arrays.asList(previewSurface, recordSurface),
                    new CameraCaptureSession.StateCallback() {
                        @Override public void onConfigured(CameraCaptureSession ready) {
                            if (owner != camera || recorder == null) { ready.close(); return; }
                            session = ready;
                            try {
                                CaptureRequest.Builder request = owner.createCaptureRequest(CameraDevice.TEMPLATE_RECORD);
                                request.addTarget(previewSurface);
                                request.addTarget(recordSurface);
                                request.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
                                ready.setRepeatingRequest(request.build(), null, cameraHandler);
                                recorder.start();
                                android.util.Log.i(LOG_TAG, "video_start_ms=" +
                                        elapsedMs(videoStartedNs, SystemClock.elapsedRealtimeNanos()));
                                recording = true;
                                recordingPaused = false;
                                preparingVideo = false;
                                showRecording(true);
                                say(sound ? "Recording video with sound" : "Recording silent video");
                            } catch (Exception e) { videoFailure(e); }
                        }
                        @Override public void onConfigureFailed(CameraCaptureSession failed) {
                            failed.close();
                            videoFailure(new IllegalStateException("Video session unavailable"));
                        }
                    }, cameraHandler);
        } catch (Exception e) { videoFailure(e); }
    }

    private void handleLiveVideoInfo(MediaRecorder owner, int what, int extra) {
        if (owner != recorder || liveSession == null) return;
        if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_APPROACHING &&
                !liveNextPrepared) {
            try {
                File next = liveSession.reserveNext();
                owner.setNextOutputFile(next);
                liveNextPrepared = true;
            } catch (Exception error) {
                android.util.Log.e(LOG_TAG, "Could not prepare next video segment", error);
                say("Video storage is running low");
            }
        } else if (what == MediaRecorder.MEDIA_RECORDER_INFO_NEXT_OUTPUT_FILE_STARTED) {
            QuickCamLiveSegments completedSession = liveSession;
            Uri destination = liveTree;
            int completed = liveUsedIndex++;
            liveNextPrepared = false;
            liveFinalizeWorker.execute(() -> {
                try {
                    completedSession.closePart(completed);
                    queueLiveUpload(completedSession, destination);
                } catch (Exception error) {
                    android.util.Log.e(LOG_TAG, "Video segment finalization failed", error);
                }
            });
        }
    }

    private void queueLiveUpload(QuickCamLiveSegments source, Uri destination) {
        if (destination == null) return;
        try {
            liveUploadWorker.execute(() -> {
                try { source.uploadPending(getContentResolver(), destination); }
                catch (Exception error) {
                    android.util.Log.w(LOG_TAG, "Live video upload awaits retry", error);
                    say("Video upload pending");
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // The durable segment journal will be retried at next launch.
        }
    }

    private void recoverLiveVideoWork() {
        String saved = getPreferences(0).getString("backup_folder", null);
        Uri destination = saved == null ? null : Uri.parse(saved);
        for (QuickCamLiveSegments source : QuickCamLiveSegments.recover(getFilesDir())) {
            try {
                if (source.isRecordingDone() && !source.isLocalPublished())
                    finalizeLiveVideo(source, -1, source.orientation(), destination);
                else queueLiveUpload(source, destination);
            } catch (Exception error) {
                android.util.Log.w(LOG_TAG, "Live recording recovery awaits retry", error);
            }
        }
    }

    private void startLiveRecoveryIfUnlocked() {
        if (secureLaunch || destroyed) return;
        android.app.KeyguardManager keyguard =
                (android.app.KeyguardManager) getSystemService(KEYGUARD_SERVICE);
        if (keyguard == null || keyguard.isDeviceLocked() || keyguard.isKeyguardLocked()) return;
        if (liveRecoveryStarted.compareAndSet(false, true))
            liveFinalizeWorker.execute(this::recoverLiveVideoWork);
    }

    private void videoFailure(Exception e) {
        finishVideo(false);
        say("Video failed: " + e.getMessage());
        createPreviewSession();
    }

    private void finishVideo(boolean resumePhoto) {
        boolean valid = recording;
        if (recorder != null) {
            if (recording) {
                try { recorder.stop(); }
                catch (RuntimeException e) { valid = false; say("Video recording could not finish"); }
            }
            recorder.reset();
            recorder.release();
            recorder = null;
        }
        if (liveSession != null) {
            QuickCamLiveSegments completed = liveSession;
            Uri destination = liveTree;
            int last = liveUsedIndex;
            int orientation = liveOrientation;
            liveSession = null;
            liveTree = null;
            liveNextPrepared = false;
            if (valid) {
                say("Saving video…");
                liveFinalizeWorker.execute(() -> finalizeLiveVideo(completed, last, orientation, destination));
            } else completed.discardEmpty();
            recording = false;
            recordingPaused = false;
            preparingVideo = false;
            showRecording(false);
            return;
        }
        if (videoFile != null) {
            try { videoFile.close(); } catch (Exception ignored) { valid = false; }
            videoFile = null;
        }
        if (videoUri != null) {
            try {
                if (valid) {
                    publishMedia(videoUri);
                    Uri saved = videoUri;
                    runOnUiThread(() -> { addShot(saved); updateCapacityEstimate(); });
                    say("Video saved");
                }
                else getContentResolver().delete(videoUri, null, null);
            } catch (Exception e) { say("Video storage failed: " + e.getMessage()); }
            videoUri = null;
        }
        recording = false;
        recordingPaused = false;
        preparingVideo = false;
        showRecording(false);
        if (!resumePhoto) return;
    }

    private void finalizeLiveVideo(QuickCamLiveSegments source, int lastIndex,
            int orientation, Uri destination) {
        Uri output = null;
        try {
            if (!source.isRecordingDone()) {
                source.closePart(lastIndex);
                source.finishRecording(lastIndex);
            }
            output = source.localOutput();
            if (output != null) {
                try (Cursor cursor = getContentResolver().query(output,
                        new String[]{MediaStore.MediaColumns.IS_PENDING}, null, null, null)) {
                    if (cursor != null && cursor.moveToFirst() && cursor.getInt(0) == 0) {
                        source.markLocalPublished();
                        queueLiveUpload(source, destination);
                        return;
                    }
                }
                try { getContentResolver().delete(output, null, null); }
                catch (Exception ignored) { }
                source.setLocalOutput(null);
            }
            output = newMedia("video/mp4", "VID_", ".mp4",
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI);
            source.setLocalOutput(output);
            List<File> segments = source.usedFiles();
            if (segments.size() == 1) {
                try (InputStream input = new FileInputStream(segments.get(0));
                     OutputStream result = getContentResolver().openOutputStream(output, "w")) {
                    if (result == null) throw new java.io.IOException("Video destination unavailable");
                    byte[] buffer = new byte[64 * 1024];
                    int count;
                    while ((count = input.read(buffer)) != -1) result.write(buffer, 0, count);
                }
            } else QuickCamMp4Joiner.join(getContentResolver(), segments, output, orientation);
            publishMedia(output);
            source.markLocalPublished();
            Uri saved = output;
            runOnUiThread(() -> { addShot(saved); updateCapacityEstimate(); });
            say("Video saved");
            queueLiveUpload(source, destination);
        } catch (Exception error) {
            android.util.Log.e(LOG_TAG, "Live video local finalization failed", error);
            if (output != null) try { getContentResolver().delete(output, null, null); }
                catch (Exception ignored) { }
            say("Video needs recovery");
        }
    }

    private Uri newMedia(String mime, String prefix, String extension, Uri collection) {
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, prefix +
                new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date()) + extension);
        values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, ALBUM);
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = getContentResolver().insert(collection, values);
        if (uri == null) throw new IllegalStateException("Cannot create media entry");
        return uri;
    }

    private void publishMedia(Uri uri) {
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.IS_PENDING, 0);
        if (getContentResolver().update(uri, values, null, null) != 1)
            throw new IllegalStateException("Cannot publish saved media");
        try {
            backupWorker.execute(() -> {
                try { backupLedger().published(uri); }
                catch (Exception error) { android.util.Log.w(LOG_TAG, "Backup identity unavailable", error); }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // Media publication has already succeeded; identity is recovered at backup time.
        }
    }

    private QuickCamBackupLedger backupLedger() {
        if (backupLedger == null) backupLedger = new QuickCamBackupLedger(getFilesDir());
        return backupLedger;
    }

    private int outputOrientation() {
        int rotation = getWindowManager().getDefaultDisplay().getRotation();
        int displayDegrees = rotation == Surface.ROTATION_90 ? 90 :
                rotation == Surface.ROTATION_180 ? 180 : rotation == Surface.ROTATION_270 ? 270 : 0;
        int device = deviceOrientationDegrees;
        if (device == OrientationEventListener.ORIENTATION_UNKNOWN) device = (360 - displayDegrees) % 360;
        return QuickCamOrientation.jpegDegrees(sensorOrientation, device, useFront);
    }

    private static android.util.Size choosePhotoSize(android.util.Size[] sizes, android.util.Size video, long maxPixels) {
        if (sizes == null || sizes.length == 0) throw new IllegalStateException("No JPEG output");
        android.util.Size best = null;
        double targetAspect = (double) video.getWidth() / video.getHeight();
        for (android.util.Size size : sizes) {
            long area = (long) size.getWidth() * size.getHeight();
            double aspect = (double) size.getWidth() / size.getHeight();
            if (area <= maxPixels && Math.abs(aspect - targetAspect) < 0.03 &&
                    (best == null || area > (long) best.getWidth() * best.getHeight())) best = size;
        }
        if (best != null) return best;
        for (android.util.Size size : sizes) {
            long area = (long) size.getWidth() * size.getHeight();
            if (area <= maxPixels && (best == null || area > (long) best.getWidth() * best.getHeight())) best = size;
        }
        if (best != null) return best;
        return Collections.min(Arrays.asList(sizes), (a, b) -> Long.compare(
                (long) a.getWidth() * a.getHeight(), (long) b.getWidth() * b.getHeight()));
    }

    private static android.util.Size chooseVideoSize(android.util.Size[] sizes, int preferredHeight) {
        if (sizes == null || sizes.length == 0) throw new IllegalStateException("No video output");
        if (preferredHeight == 720) {
            for (android.util.Size size : sizes) if (size.getWidth() == 1280 && size.getHeight() == 720) return size;
        }
        for (android.util.Size size : sizes) if (size.getWidth() == 1920 && size.getHeight() == 1080) return size;
        for (android.util.Size size : sizes) if (size.getWidth() == 1280 && size.getHeight() == 720) return size;
        return Collections.min(Arrays.asList(sizes), (a, b) -> Long.compare(
                Math.abs((long) a.getWidth() * a.getHeight() - 1280L * 720),
                Math.abs((long) b.getWidth() * b.getHeight() - 1280L * 720)));
    }

    private static android.util.Size choosePreviewSize(android.util.Size[] sizes, android.util.Size video) {
        if (sizes == null || sizes.length == 0) throw new IllegalStateException("No preview output");
        for (android.util.Size size : sizes) if (size.equals(video)) return size;
        return Collections.min(Arrays.asList(sizes), (a, b) -> Long.compare(
                Math.abs((long) a.getWidth() * a.getHeight() - (long) video.getWidth() * video.getHeight()),
                Math.abs((long) b.getWidth() * b.getHeight() - (long) video.getWidth() * video.getHeight())));
    }

    private void configurePreviewTransform() {
        if (previewSize == null || preview.getWidth() == 0 || preview.getHeight() == 0) return;
        float width = preview.getWidth();
        float height = preview.getHeight();
        int displayDegrees = preview.getDisplay().getRotation() * 90;
        int relative = (sensorOrientation + (useFront ? displayDegrees : -displayDegrees) + 360) % 360;
        boolean swapped = relative % 180 != 0;
        boolean sensorSideways = sensorOrientation % 180 != 0;
        float sourceWidth = (sensorSideways == swapped) ? previewSize.getHeight() : previewSize.getWidth();
        float sourceHeight = (sensorSideways == swapped) ? previewSize.getWidth() : previewSize.getHeight();
        float xFactor = width / sourceWidth;
        float yFactor = height / sourceHeight;
        float fill = Math.max(xFactor, yFactor);
        float matrixX = swapped ? fill / xFactor : (height / width) * fill / yFactor;
        float matrixY = swapped ? fill / yFactor : (width / height) * fill / xFactor;
        Matrix transform = new Matrix();
        transform.setScale(matrixX, matrixY, width / 2f, height / 2f);
        transform.postRotate(-displayDegrees, width / 2f, height / 2f);
        preview.setTransform(transform);
    }

    private void addShot(Uri uri) { addShot(uri, isVideo(uri) ? "VIDEO" : QuickCamProjects.UNCLASSIFIED); }

    private void addShot(Uri uri, String modeKind) {
        addShot(new MediaEntry(uri, System.currentTimeMillis(), isVideo(uri), true,
                null, modeKind, uri));
    }

    private MediaEntry projectEntry(QuickCamProjects.Project project, boolean currentSession) {
        return new MediaEntry(QuickCamProjects.projectUri(project.id), project.createdMs, false,
                currentSession, project.id, project.kind, project.cover());
    }

    private void upsertProject(QuickCamProjects.Project project, boolean currentSession) {
        if (currentSession) sessionProjectIds.add(project.id);
        thumbnails.remove(QuickCamProjects.projectUri(project.id).toString());
        synchronizeProjects();
    }

    private void synchronizeProjects() {
        if (shotStrip == null || destroyed) return;
        mediaEntries.removeIf(entry -> entry.projectId != null ||
                (!entry.video && projects.containsFrame(entry.uri)));
        for (QuickCamProjects.Project project : projects.all()) {
            mediaEntries.add(projectEntry(project, sessionProjectIds.contains(project.id)));
        }
        Arrays.fill(expandedDirtyPages, true);
        renderShotStrip();
    }

    private boolean isVideo(Uri uri) { return uri.toString().contains("/video/"); }

    private MediaEntry entryAt(int index) { return (MediaEntry) shotTiles.get(index).getTag(); }

    private boolean visibleInRoll(MediaEntry entry) {
        return visibleInRoll(entry, mediaFilter);
    }

    private boolean visibleInRoll(MediaEntry entry, int filter) {
        if (entry.projectId == null && !entry.video && projects.containsFrame(entry.uri)) return false;
        if (!(scopeMode == 1 || (scopeMode == 0 && entry.currentSession) ||
                (scopeMode == 2 && isKeep(entry.uri)))) return false;
        switch (filter) {
            case 0: return true;
            case 1: return !entry.video && entry.projectId == null &&
                    !QuickCamProjects.MERGED.equals(entry.modeKind);
            case 2: return entry.video;
            case 3: return QuickCamProjects.SINGLE.equals(entry.modeKind);
            case 4: return QuickCamProjects.BURST.equals(entry.modeKind);
            case 5: return QuickCamProjects.INTERVAL.equals(entry.modeKind);
            case 6: return QuickCamProjects.STOP_MOTION.equals(entry.modeKind);
            case 7: return QuickCamProjects.MERGED.equals(entry.modeKind);
            case 8: return QuickCamProjects.ALBUM.equals(entry.modeKind);
            default: return false;
        }
    }

    private void addShot(MediaEntry entry) {
        if (destroyed) return;
        if (shotStrip == null) return;
        if (entry.projectId == null && !entry.video && projects.containsFrame(entry.uri)) return;
        for (MediaEntry existing : mediaEntries) {
            if (existing.uri.equals(entry.uri)) {
                if (entry.currentSession && !existing.currentSession) {
                    existing.currentSession = true;
                    renderShotStrip();
                }
                if (entry.projectId != null && !entry.coverUri.equals(existing.coverUri)) {
                    existing.coverUri = entry.coverUri;
                    thumbnails.remove(entry.uri.toString());
                    renderShotStrip();
                }
                return;
            }
        }
        mediaEntries.add(entry);
        if (!visibleInRoll(entry)) return;
        insertTile(entry);
        Arrays.fill(expandedDirtyPages, true);
        if (!galleryBatchUpdating) renderExpandedGallery();
        if (entry.currentSession) shotScroll.post(() -> shotScroll.smoothScrollTo(0, 0));
    }

    private int newestFirst(MediaEntry a, MediaEntry b) {
        int time = Long.compare(b.takenMs, a.takenMs);
        return time != 0 ? time : b.uri.toString().compareTo(a.uri.toString());
    }

    private void renderShotStrip() {
        if (shotStrip == null) return;
        shotStrip.removeAllViews();
        shotTiles.clear();
        ArrayList<MediaEntry> visible = new ArrayList<>();
        for (MediaEntry entry : mediaEntries) if (visibleInRoll(entry)) visible.add(entry);
        visible.sort(this::newestFirst);
        Set<String> kept = keptUris();
        for (MediaEntry entry : visible) insertTileAt(entry, shotTiles.size(), kept);
        requestFirstShotThumbnails();
        shotScroll.postOnAnimation(this::requestVisibleShotThumbnails);
        shotScroll.post(() -> shotScroll.scrollTo(0, 0));
        renderExpandedGallery();
        maybeReportGalleryReady();
    }

    private void maybeReportGalleryReady() {
        if (galleryReadyArmed || galleryReadyReported || galleryScopeStartedNs == 0 ||
                scopeMode != 1 || !galleryLoaded || galleryLoading || shotScroll == null) return;
        for (int i = 0; i < Math.min(4, shotTiles.size()); i++) {
            ImageView image = (ImageView) shotTiles.get(i).getChildAt(0);
            if (image.getDrawable() == null) return;
        }
        galleryReadyArmed = true;
        int revision = galleryReadyRevision;
        shotScroll.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                if (shotScroll.getViewTreeObserver().isAlive()) {
                    shotScroll.getViewTreeObserver().removeOnPreDrawListener(this);
                }
                if (revision == galleryReadyRevision && !galleryReadyReported && scopeMode == 1) {
                    galleryReadyReported = true;
                    android.util.Log.i(LOG_TAG, "gallery_first_four_predraw_ms=" +
                            elapsedMs(galleryScopeStartedNs, SystemClock.elapsedRealtimeNanos()));
                }
                return true;
            }
        });
        shotScroll.invalidate();
    }

    private void insertTile(MediaEntry entry) {
        int position = 0;
        for (FrameLayout shown : shotTiles) {
            MediaEntry prior = (MediaEntry) shown.getTag();
            if (newestFirst(entry, prior) < 0) break;
            position++;
        }
        insertTileAt(entry, position, keptUris());
    }

    private void insertTileAt(MediaEntry entry, int position, Set<String> kept) {
        FrameLayout tile = new FrameLayout(this);
        LinearLayout.LayoutParams tileParams = new LinearLayout.LayoutParams(dp(68), dp(68));
        tileParams.setMargins(dp(3), dp(2), dp(3), dp(2));
        shotStrip.addView(tile, position, tileParams);
        shotTiles.add(position, tile);
        tile.setTag(entry);
        updateTileKeep(tile, kept);
        ImageView image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        FrameLayout.LayoutParams imageParams = new FrameLayout.LayoutParams(-1, -1);
        imageParams.setMargins(dp(3), dp(3), dp(3), dp(3));
        tile.addView(image, imageParams);
        if (position < 8) requestThumbnail(image, entry);
        addMediaBadge(tile, entry, 25, 5);
        tile.setOnClickListener(v -> openMediaEntry(entry));
    }

    private void requestFirstShotThumbnails() {
        for (int i = 0; i < Math.min(8, shotTiles.size()); i++) {
            FrameLayout tile = shotTiles.get(i);
            requestThumbnail((ImageView) tile.getChildAt(0), (MediaEntry) tile.getTag());
        }
    }

    private void requestVisibleShotThumbnails() {
        if (shotScroll == null || shotScroll.getWidth() == 0) return;
        int min = shotScroll.getScrollX() - dp(136);
        int max = shotScroll.getScrollX() + shotScroll.getWidth() + dp(136);
        for (FrameLayout tile : shotTiles) {
            if (tile.getRight() >= min && tile.getLeft() <= max) {
                requestThumbnail((ImageView) tile.getChildAt(0), (MediaEntry) tile.getTag());
            }
        }
    }

    private void requestVisibleExpandedThumbnails(int page) {
        ScrollView scroll = expandedScrolls[page];
        LinearLayout items = expandedItemPages[page];
        if (scroll == null || items == null || scroll.getHeight() == 0) return;
        int min = scroll.getScrollY() - dp(120);
        int max = scroll.getScrollY() + scroll.getHeight() + dp(120);
        for (int row = 0; row < items.getChildCount(); row++) {
            View child = items.getChildAt(row);
            if (!(child instanceof LinearLayout)) continue;
            if (child.getBottom() < min || child.getTop() > max) continue;
            LinearLayout tiles = (LinearLayout) child;
            for (int column = 0; column < tiles.getChildCount(); column++) {
                FrameLayout tile = (FrameLayout) tiles.getChildAt(column);
                requestThumbnail((ImageView) tile.getChildAt(0), (MediaEntry) tile.getTag());
            }
        }
    }

    private void queueVisibleExpandedThumbnails(int page) {
        ScrollView scroll = expandedScrolls[page];
        if (scroll == null || expandedThumbnailRequestQueued[page]) return;
        expandedThumbnailRequestQueued[page] = true;
        scroll.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                if (scroll.getViewTreeObserver().isAlive()) {
                    scroll.getViewTreeObserver().removeOnPreDrawListener(this);
                }
                expandedThumbnailRequestQueued[page] = false;
                scroll.post(() -> requestVisibleExpandedThumbnails(page));
                return true;
            }
        });
        scroll.invalidate();
    }

    private void requestThumbnail(ImageView image, MediaEntry entry) {
        if (image.getDrawable() != null) return;
        String key = entry.uri.toString();
        Bitmap cached = thumbnails.get(key);
        if (cached != null) {
            image.setImageBitmap(cached);
            maybeReportGalleryReady();
            maybeReportExpandedReady();
            return;
        }
        ArrayList<ImageView> waiting = thumbnailRequests.get(key);
        if (waiting != null) {
            if (!waiting.contains(image)) waiting.add(image);
            return;
        }
        waiting = new ArrayList<>();
        waiting.add(image);
        thumbnailRequests.put(key, waiting);
        reviewLoads.execute(() -> {
            Bitmap bitmap = thumbnail(entry);
            if (!destroyed) runOnUiThread(() -> {
                ArrayList<ImageView> targets = thumbnailRequests.remove(key);
                if (targets != null && bitmap != null) {
                    for (ImageView target : targets) {
                        if (target.getParent() != null) target.setImageBitmap(bitmap);
                    }
                }
                maybeReportGalleryReady();
                maybeReportExpandedReady();
            });
        });
    }

    private String entryLabel(MediaEntry entry) {
        if (entry.video) return "video";
        if (QuickCamProjects.ALBUM.equals(entry.modeKind)) return "Photo Album";
        if (QuickCamProjects.STOP_MOTION.equals(entry.modeKind)) return "Stop Motion project";
        if (QuickCamProjects.BURST.equals(entry.modeKind)) return "Burst project";
        if (QuickCamProjects.INTERVAL.equals(entry.modeKind)) return "Interval project";
        if (QuickCamProjects.MERGED.equals(entry.modeKind)) return "Merged Burst photo";
        return "photo";
    }

    private QuickCamIcon.Shape badgeShape(MediaEntry entry) {
        if (entry.video) return QuickCamIcon.Shape.VIDEO_CAMERA;
        switch (entry.modeKind) {
            case QuickCamProjects.BURST: return QuickCamIcon.Shape.BURST_PROJECT;
            case QuickCamProjects.INTERVAL: return QuickCamIcon.Shape.INTERVAL_PROJECT;
            case QuickCamProjects.STOP_MOTION: return QuickCamIcon.Shape.STOP_MOTION_PROJECT;
            case QuickCamProjects.MERGED: return QuickCamIcon.Shape.MERGED_PROJECT;
            case QuickCamProjects.ALBUM: return QuickCamIcon.Shape.FOLDER;
            default: return null;
        }
    }

    private void addMediaBadge(FrameLayout tile, MediaEntry entry, int size, int margin) {
        QuickCamIcon.Shape shape = badgeShape(entry);
        if (shape == null) return;
        ImageView badge = new ImageView(this);
        badge.setImageDrawable(new QuickCamIcon(shape));
        badge.setBackgroundColor(0xBB111111);
        badge.setPadding(dp(2), dp(2), dp(2), dp(2));
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(dp(size), dp(size),
                Gravity.END | Gravity.BOTTOM);
        params.setMargins(0, 0, dp(margin), dp(margin));
        tile.addView(badge, params);
    }

    private void openMediaEntry(MediaEntry entry) {
        if (secureLaunch && !entry.currentSession) return;
        showReview(entry.uri);
    }

    private void installGalleryTileDrag(FrameLayout tile, MediaEntry entry) {
        tile.setOnTouchListener(new View.OnTouchListener() {
            private float downX, downY;
            private boolean dragging, armed, scrolling;
            private Runnable arm;
            @Override public boolean onTouch(View view, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = event.getRawX(); downY = event.getRawY();
                        dragging = false; armed = false; scrolling = false;
                        if (!entry.video && entry.projectId == null) {
                            arm = () -> armed = true;
                            tile.postDelayed(arm, 320);
                        }
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = event.getRawX() - downX, dy = event.getRawY() - downY;
                        if (!armed && !dragging && Math.abs(dy) > dp(12) &&
                                Math.abs(dy) > Math.abs(dx) * 1.2f) {
                            if (arm != null) tile.removeCallbacks(arm);
                            arm = null;
                            scrolling = true;
                        }
                        if (scrolling) return false;
                        if (!dragging && !entry.video && entry.projectId == null &&
                                (armed || Math.abs(dx) > Math.abs(dy) * 1.2f) &&
                                Math.hypot(dx, dy) > dp(20)) {
                            if (arm != null) tile.removeCallbacks(arm);
                            tile.getParent().requestDisallowInterceptTouchEvent(true);
                            dragging = tile.startDragAndDrop(ClipData.newPlainText("photo", entry.uri.toString()),
                                    new View.DragShadowBuilder(tile), entry.uri, 0);
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (arm != null) tile.removeCallbacks(arm);
                        if (!dragging && !scrolling && Math.hypot(event.getRawX() - downX,
                                event.getRawY() - downY) < dp(18)) openMediaEntry(entry);
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        if (arm != null) tile.removeCallbacks(arm);
                        return true;
                    default: return true;
                }
            }
        });
        tile.setOnDragListener((view, event) -> {
            Object source = event.getLocalState();
            boolean acceptable = source instanceof Uri && !source.equals(entry.uri) && !entry.video &&
                    (entry.projectId == null || QuickCamProjects.ALBUM.equals(entry.modeKind));
            if (event.getAction() == DragEvent.ACTION_DRAG_STARTED) return acceptable;
            if (!acceptable) return false;
            if (event.getAction() == DragEvent.ACTION_DRAG_ENTERED) {
                tile.setBackgroundColor(0xFF2B7391);
                return true;
            }
            if (event.getAction() == DragEvent.ACTION_DRAG_EXITED ||
                    event.getAction() == DragEvent.ACTION_DRAG_ENDED) {
                tile.setBackgroundColor(Color.TRANSPARENT);
                return true;
            }
            if (event.getAction() == DragEvent.ACTION_DROP) {
                tile.setBackgroundColor(Color.TRANSPARENT);
                Uri photo = (Uri) source;
                if (entry.projectId != null) addPhotoToAlbum(entry.projectId, photo);
                else askCreateAlbum(photo, entry.uri);
                return true;
            }
            return true;
        });
    }

    private void askCreateAlbum(Uri first, Uri second) {
        EditText name = new EditText(this);
        name.setSingleLine(true);
        name.setText("Photo Album");
        name.selectAll();
        new AlertDialog.Builder(this).setTitle("Create Photo Album?")
                .setMessage("Group these two photos in the QuickCam gallery. The original files stay in Android storage.")
                .setView(name)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Create", (dialog, which) -> {
                    try {
                        QuickCamProjects.Project album = projects.createAlbum(name.getText().toString(), first, second);
                        sessionProjectIds.add(album.id);
                        synchronizeProjects();
                        say("Photo Album created");
                    } catch (Exception error) { say("Could not create album"); }
                }).show();
    }

    private void addPhotoToAlbum(String projectId, Uri photo) {
        try {
            QuickCamProjects.Project album = projects.addToAlbum(projectId, photo);
            sessionProjectIds.add(projectId);
            thumbnails.remove(QuickCamProjects.projectUri(projectId).toString());
            synchronizeProjects();
            say("Photo added to " + album.title);
        } catch (Exception error) { say("Could not add photo to album"); }
    }

    private void loadRecentShots() {
        long started = SystemClock.elapsedRealtimeNanos();
        ArrayList<MediaEntry> recent = new ArrayList<>();
        boolean photos = loadRecentCollection(recent, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false);
        boolean videos = loadRecentCollection(recent, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true);
        for (QuickCamProjects.Project project : projects.all()) {
            recent.add(projectEntry(project, sessionProjectIds.contains(project.id)));
        }
        recent.sort((a, b) -> {
            int byTime = Long.compare(a.takenMs, b.takenMs);
            return byTime != 0 ? byTime : a.uri.toString().compareTo(b.uri.toString());
        });
        ArrayList<MediaEntry> warm = new ArrayList<>(recent);
        warm.sort(this::newestFirst);
        android.util.Log.i(LOG_TAG, "gallery_metadata_query_ms=" +
                elapsedMs(started, SystemClock.elapsedRealtimeNanos()) + " gallery_entries=" + recent.size());
        if (!destroyed) runOnUiThread(() -> {
            if (destroyed) return;
            galleryLoading = false;
            galleryLoaded = photos && videos;
            galleryBatchUpdating = true;
            for (MediaEntry entry : recent) addShot(entry);
            galleryBatchUpdating = false;
            maybeReportGalleryReady();
            android.util.Log.i(LOG_TAG, "gallery_metadata_apply_ms=" +
                    elapsedMs(started, SystemClock.elapsedRealtimeNanos()));
            Arrays.fill(expandedDirtyPages, true);
            renderExpandedGallery();
            root.postDelayed(this::prewarmExpandedGallery, 300);
            if (!galleryLoaded) say("Some gallery media could not load");
        });
        for (int i = 0; i < Math.min(12, warm.size()) && !destroyed; i++) thumbnail(warm.get(i));
    }

    private Bitmap thumbnail(MediaEntry entry) {
        String key = entry.uri.toString();
        Bitmap cached = thumbnails.get(key);
        if (cached != null) return cached;
        Bitmap decoded = entry.video ? decodeVideoThumbnail(entry.uri, 240) : decode(entry.coverUri, 240);
        if (decoded != null) thumbnails.put(key, decoded);
        return decoded;
    }

    private boolean loadRecentCollection(ArrayList<MediaEntry> recent, Uri collection, boolean video) {
        String[] projection = {MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATE_ADDED,
                MediaStore.MediaColumns.DISPLAY_NAME};
        String where = MediaStore.MediaColumns.RELATIVE_PATH + "=? OR " +
                MediaStore.MediaColumns.RELATIVE_PATH + "=?";
        String[] paths = {ALBUM, ALBUM + "/"};
        String order = MediaStore.MediaColumns.DATE_ADDED + " DESC, " + MediaStore.MediaColumns._ID + " DESC";
        try (Cursor cursor = getContentResolver().query(collection, projection, where, paths, order)) {
            if (cursor == null) return false;
            int count = 0;
            while (cursor.moveToNext() && count++ < 30) {
                Uri uri = ContentUris.withAppendedId(collection, cursor.getLong(0));
                if (!video && projects.containsFrame(uri)) continue;
                String kind = video ? "VIDEO" : projects.mediaKind(uri);
                String name = cursor.getString(2);
                if (!video && QuickCamProjects.UNCLASSIFIED.equals(kind) && name != null &&
                        name.startsWith("STACK_")) kind = QuickCamProjects.MERGED;
                recent.add(new MediaEntry(uri, cursor.getLong(1) * 1000, video, false,
                        null, kind, uri));
            }
            return true;
        } catch (Exception error) {
            android.util.Log.w(LOG_TAG, "Recent media review unavailable", error);
            return false;
        }
    }

    private boolean isKeep(Uri uri) {
        return keptUris().contains(uri.toString());
    }

    private Set<String> keptUris() {
        android.content.SharedPreferences preferences = getPreferences(0);
        Set<String> saved = new HashSet<>(preferences.getStringSet("kept_media", Collections.emptySet()));
        String previous = preferences.getString("keep_media", null);
        if (previous != null && !previous.isEmpty()) saved.add(previous);
        previous = preferences.getString("best_shot", null);
        if (previous != null && !previous.isEmpty()) saved.add(previous);
        return saved;
    }

    private void loadKeptShots() {
        ArrayList<MediaEntry> kept = new ArrayList<>();
        for (String saved : keptUris()) {
            Uri uri = Uri.parse(saved);
            if (QuickCamProjects.isProjectUri(uri)) {
                QuickCamProjects.Project project = projects.get(QuickCamProjects.projectId(uri));
                if (project != null) kept.add(projectEntry(project, sessionProjectIds.contains(project.id)));
                continue;
            }
            try (Cursor cursor = getContentResolver().query(uri,
                    new String[]{MediaStore.MediaColumns.DATE_ADDED}, null, null, null)) {
                if (cursor != null && cursor.moveToFirst()) {
                    if (!projects.containsFrame(uri)) kept.add(new MediaEntry(uri,
                            cursor.getLong(0) * 1000, isVideo(uri), false,
                            null, isVideo(uri) ? "VIDEO" : projects.mediaKind(uri), uri));
                }
            } catch (Exception error) {
                android.util.Log.w(LOG_TAG, "Kept media unavailable: " + uri, error);
            }
        }
        if (!destroyed) runOnUiThread(() -> {
            if (destroyed) return;
            galleryBatchUpdating = true;
            for (MediaEntry entry : kept) addShot(entry);
            galleryBatchUpdating = false;
            Arrays.fill(expandedDirtyPages, true);
            renderExpandedGallery();
        });
    }

    private void updateTileKeep(FrameLayout tile) {
        updateTileKeep(tile, keptUris());
    }

    private void updateTileKeep(FrameLayout tile, Set<String> kept) {
        MediaEntry entry = (MediaEntry) tile.getTag();
        boolean marked = kept.contains(entry.uri.toString());
        tile.setBackgroundColor(scopeMode != 2 && marked ? 0xFFFFC107 : 0xFF555555);
        tile.setContentDescription("Open " + entryLabel(entry) +
                (marked ? ", marked as keep" : ""));
    }

    private void openProjectEditor(String projectId) {
        if ((secureLaunch && !sessionProjectIds.contains(projectId)) ||
                projectEditor != null || projects.get(projectId) == null) return;
        hud.setVisibility(View.GONE);
        showProjectEditor(projectId, null);
    }

    private void openVideoEditor(Uri uri) {
        if (projectEditor != null) return;
        if (secureLaunch) {
            boolean current = false;
            for (MediaEntry entry : mediaEntries) {
                if (entry.video && entry.currentSession && entry.uri.equals(uri)) { current = true; break; }
            }
            if (!current) return;
        }
        showProjectEditor(null, uri);
    }

    private void showProjectEditor(String projectId, Uri uri) {
        if (reviewSequence != null) reviewSequence.stop();
        if (reviewVideo != null && reviewVideo.isPlaying()) reviewVideo.pause();
        ProjectEditorView panel = new ProjectEditorView(this, projects, projectId, uri,
                new ProjectEditorView.Listener() {
                    @Override public void onProjectChanged(String changedId) {
                        if (changedId != null) thumbnails.remove(QuickCamProjects.projectUri(changedId).toString());
                        synchronizeProjects();
                        if (activeStopMotionId != null && projects.get(activeStopMotionId) == null) {
                            activeStopMotionId = null;
                            synchronized (stopMotionUris) { stopMotionUris.clear(); }
                            hideGhost();
                        }
                        if (activeStopMotionId != null && activeStopMotionId.equals(changedId)) {
                            QuickCamProjects.Project activeProject = projects.get(changedId);
                            synchronized (stopMotionUris) {
                                stopMotionUris.clear();
                                if (activeProject != null) stopMotionUris.addAll(activeProject.frames);
                            }
                            if (captureMode == 3) refreshGhost();
                        }
                        reviewLoads.execute(QuickCamActivity.this::loadRecentShots);
                    }
                    @Override public void onResumeStopMotion(String resumeId) {
                        QuickCamProjects.Project resume = projects.get(resumeId);
                        if (resume == null) return;
                        closeProjectEditor();
                        closeReview();
                        activeStopMotionId = resumeId;
                        synchronized (stopMotionUris) {
                            stopMotionUris.clear();
                            stopMotionUris.addAll(resume.frames);
                        }
                        captureMode = 3;
                        updateModeButton();
                        setGalleryPosition(1);
                        say("Stop Motion project resumed");
                    }
                    @Override public boolean isKept(Uri kept) { return isKeep(kept); }
                    @Override public void toggleKeep(Uri kept) {
                        Set<String> chosen = keptUris();
                        if (!chosen.add(kept.toString())) chosen.remove(kept.toString());
                        getPreferences(0).edit().putStringSet("kept_media", chosen)
                                .remove("keep_media").remove("best_shot").apply();
                        if (scopeMode == 2 && !chosen.contains(kept.toString()))
                            projectEditor.requestLeave(QuickCamActivity.this::closeProjectEditor);
                        renderShotStrip();
                    }
                    @Override public void onClose() { closeProjectEditor(); }
                });
        projectEditor = panel;
        root.addView(panel, new FrameLayout.LayoutParams(-1, -1));
    }

    private void closeProjectEditor() {
        if (projectEditor == null) return;
        ProjectEditorView closing = projectEditor;
        projectEditor = null;
        closing.close();
        root.removeView(closing);
        if (active && review != null) {
            int match = -1;
            for (int i = 0; i < shotTiles.size(); i++) {
                if (entryAt(i).uri.equals(reviewUri)) { match = i; break; }
            }
            if (match >= 0) showReviewItem(match, 0);
            else closeReview();
        }
    }

    private void closeReview() {
        if (reviewMediaView != null) reviewMediaView.animate().cancel();
        if (outgoingReview != null) outgoingReview.animate().cancel();
        if (reviewVideo != null) { reviewVideo.stopPlayback(); reviewVideo = null; }
        if (reviewSequence != null) { reviewSequence.close(); reviewSequence = null; }
        reviewVideoPoster = null;
        if (outgoingReviewVideo != null) { outgoingReviewVideo.stopPlayback(); outgoingReviewVideo = null; }
        if (outgoingReviewSequence != null) { outgoingReviewSequence.close(); outgoingReviewSequence = null; }
        if (review != null) { root.removeView(review); review = null; }
        reviewMediaLayer = null;
        reviewMediaView = null;
        reviewControls = null;
        outgoingReview = null;
        reviewTransitioning = false;
        reviewPosition = -1;
        reviewUri = null;
    }

    private void navigateReview(int index) {
        if (reviewTransitioning || review == null || index < 0 || index >= shotTiles.size()) return;
        MediaEntry target = entryAt(index);
        if (secureLaunch && !target.currentSession) return;
        int direction = index > reviewPosition ? 1 : -1;
        showReviewItem(index, direction);
    }

    private void showReview(Uri uri) {
        if (review != null) return;
        int index = -1;
        for (int i = 0; i < shotTiles.size(); i++) {
            if (uri.equals(entryAt(i).uri)) { index = i; break; }
        }
        if (index < 0 || (secureLaunch && !entryAt(index).currentSession)) return;
        FrameLayout panel = new FrameLayout(this);
        panel.setBackgroundColor(Color.BLACK);
        reviewMediaLayer = new FrameLayout(this);
        reviewMediaLayer.setBackgroundColor(Color.BLACK);
        panel.addView(reviewMediaLayer, new FrameLayout.LayoutParams(-1, -1));
        reviewControls = new LinearLayout(this);
        reviewControls.setOrientation(LinearLayout.VERTICAL);
        reviewControls.setBackgroundColor(0xBB111111);
        panel.addView(reviewControls, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        review = panel;
        root.addView(panel, new FrameLayout.LayoutParams(-1, -1));
        showReviewItem(index, 0);
    }

    private void showReviewItem(int position, int direction) {
        MediaEntry entry = entryAt(position);
        Uri uri = entry.uri;
        View old = reviewMediaView;
        VideoView oldVideo = reviewVideo;
        SequencePreviewView oldSequence = reviewSequence;
        View incoming;
        if (entry.projectId != null) {
            QuickCamProjects.Project project = projects.get(entry.projectId);
            SequencePreviewView sequence = new SequencePreviewView(this,
                    project == null ? Collections.emptyList() : project.frames,
                    project == null ? 500 : project.frameMs, reviewTilePoster(position));
            sequence.setOnTouchListener((view, event) -> reviewSwipe(event, position));
            reviewSequence = sequence;
            reviewVideo = null;
            reviewVideoPoster = null;
            incoming = sequence;
        } else if (entry.video) {
            FrameLayout videoFrame = new FrameLayout(this);
            VideoView video = new VideoView(this);
            videoFrame.addView(video, new FrameLayout.LayoutParams(-1, -1));
            video.setVideoURI(uri);
            ImageView poster = new ImageView(this);
            poster.setScaleType(ImageView.ScaleType.FIT_CENTER);
            poster.setImageDrawable(reviewTilePoster(position));
            videoFrame.addView(poster, new FrameLayout.LayoutParams(-1, -1));
            video.setOnErrorListener((player, what, extra) -> {
                poster.setVisibility(View.VISIBLE);
                say("Video could not play");
                return true;
            });
            reviewVideo = video;
            reviewVideoPoster = poster;
            reviewSequence = null;
            video.setOnTouchListener((view, event) -> reviewSwipe(event, position));
            poster.setOnTouchListener((view, event) -> reviewSwipe(event, position));
            incoming = videoFrame;
            fullReviewLoads.execute(() -> {
                Bitmap bitmap = decodeVideoThumbnail(uri, 900);
                if (bitmap != null && !destroyed) runOnUiThread(() -> {
                    if (!destroyed && reviewMediaView == videoFrame) poster.setImageBitmap(bitmap);
                });
            });
        } else {
            ReviewZoomImageView image = new ReviewZoomImageView(this,
                    offset -> navigateReview(position + offset));
            image.setImageDrawable(reviewTilePoster(position));
            reviewVideo = null;
            reviewVideoPoster = null;
            reviewSequence = null;
            incoming = image;
            fullReviewLoads.execute(() -> {
                Bitmap bitmap = decode(uri, 1800);
                if (bitmap != null && !destroyed) runOnUiThread(() -> {
                    if (!destroyed && reviewMediaView == image) image.setImageBitmap(bitmap);
                });
            });
        }
        reviewPosition = position;
        reviewUri = uri;
        reviewMediaView = incoming;
        reviewMediaLayer.addView(incoming, new FrameLayout.LayoutParams(-1, -1));
        renderReviewControls(entry, position);
        if (old == null) return;
        if (direction == 0) {
            if (oldVideo != null) oldVideo.stopPlayback();
            if (oldSequence != null) oldSequence.close();
            reviewMediaLayer.removeView(old);
            return;
        }
        int distance = Math.max(reviewMediaLayer.getWidth(), root.getWidth());
        reviewTransitioning = true;
        outgoingReview = old;
        outgoingReviewVideo = oldVideo;
        outgoingReviewSequence = oldSequence;
        FrameLayout mediaLayer = reviewMediaLayer;
        incoming.setTranslationX(direction * distance);
        incoming.animate().translationX(0).setDuration(240).start();
        old.animate().translationX(-direction * distance).setDuration(240).withEndAction(() -> {
            if (outgoingReview == old) {
                if (outgoingReviewVideo != null) outgoingReviewVideo.stopPlayback();
                if (outgoingReviewSequence != null) outgoingReviewSequence.close();
                mediaLayer.removeView(old);
                outgoingReview = null;
                outgoingReviewVideo = null;
                outgoingReviewSequence = null;
                reviewTransitioning = false;
            }
        }).start();
    }

    private Drawable reviewTilePoster(int position) {
        View thumbnail = shotTiles.get(position).getChildAt(0);
        if (!(thumbnail instanceof ImageView)) return null;
        Drawable small = ((ImageView) thumbnail).getDrawable();
        return small == null ? null : small.getConstantState() == null ? small :
                small.getConstantState().newDrawable().mutate();
    }

    private void renderReviewControls(MediaEntry entry, int position) {
        reviewControls.removeAllViews();
        Uri uri = entry.uri;
        if (entry.projectId != null && reviewSequence != null) {
            LinearLayout playback = new LinearLayout(this);
            reviewControls.addView(playback);
            SequencePreviewView sequence = reviewSequence;
            Button play = button("Play", "Play project preview", playback, sequence::play);
            Button stop = button("Stop", "Stop project preview", playback, sequence::stop);
            icon(play, QuickCamIcon.Shape.PLAY);
            icon(stop, QuickCamIcon.Shape.STOP);
        } else if (entry.video) {
            LinearLayout playback = new LinearLayout(this);
            reviewControls.addView(playback);
            VideoView video = reviewVideo;
            ImageView poster = reviewVideoPoster;
            Button play = button("Play", "Play video", playback, () -> {
                poster.setVisibility(View.GONE);
                video.start();
            });
            Button pause = button("Pause", "Pause video playback", playback, video::pause);
            Button stop = button("Stop", "Stop video playback", playback, () -> {
                video.stopPlayback();
                video.setVideoURI(uri);
                poster.setVisibility(View.VISIBLE);
            });
            icon(play, QuickCamIcon.Shape.PLAY);
            icon(pause, QuickCamIcon.Shape.PAUSE);
            icon(stop, QuickCamIcon.Shape.STOP);
        }
        LinearLayout navigation = new LinearLayout(this);
        reviewControls.addView(navigation);
        Button previous = button("Previous", "Review previous item", navigation, () -> navigateReview(position - 1));
        Button next = button("Next", "Review next item", navigation, () -> navigateReview(position + 1));
        previous.setEnabled(position > 0);
        next.setEnabled(position < shotTiles.size() - 1);
        LinearLayout actions = new LinearLayout(this);
        reviewControls.addView(actions);
        button("Close", "Close review", actions, this::closeReview);
        button(isKeep(uri) ? "Remove Keep" : "Mark as Keep", "Toggle keep for this item", actions, () -> {
            Set<String> kept = keptUris();
            boolean wasKept = !kept.add(uri.toString());
            if (wasKept) kept.remove(uri.toString());
            getPreferences(0).edit().putStringSet("kept_media", kept)
                    .remove("keep_media").remove("best_shot").apply();
            if (scopeMode == 2 && wasKept) {
                closeReview();
                renderShotStrip();
            } else {
                for (FrameLayout tile : shotTiles) updateTileKeep(tile);
                ((Button) actions.getChildAt(1)).setText(wasKept ? "Mark as Keep" : "Remove Keep");
            }
            say(wasKept ? "Removed from Kept" : "Marked as keep");
        });
        button("Edit", entry.projectId != null || entry.video ? "Open project editor" :
                "Crop rotate or apply a look to a copy", actions, () -> {
            if (entry.projectId != null) openProjectEditor(entry.projectId);
            else if (entry.video) openVideoEditor(uri);
            else showEditor(uri);
        });
    }

    private void showEditor(Uri uri) {
        if (editor != null) return;
        if (secureLaunch) {
            boolean current = false;
            for (MediaEntry entry : mediaEntries) {
                if (entry.currentSession && entry.uri.equals(uri)) { current = true; break; }
            }
            if (!current) return;
        }
        editorCrop = 0;
        editorTurns = 0;
        editorLook = PhotoTools.Look.ORIGINAL;
        FrameLayout panel = new FrameLayout(this);
        panel.setBackgroundColor(Color.BLACK);
        editorImage = new ImageView(this);
        editorImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        panel.addView(editorImage, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setBackgroundColor(0xDD161616);
        LinearLayout transforms = new LinearLayout(this);
        controls.addView(transforms);
        button("Crop: Full", "Choose full, center square or center four by three crop", transforms, () -> {
            editorCrop = (editorCrop + 1) % 3;
            ((Button) transforms.getChildAt(0)).setText(new String[]{"Crop: Full", "Crop: Square", "Crop: 4:3"}[editorCrop]);
            updateEditorPreview();
        });
        button("Rotate ↻", "Rotate photo clockwise", transforms, () -> {
            editorTurns = (editorTurns + 1) % 4;
            updateEditorPreview();
        });
        button("Look: Original", "Choose original, mono, warm or cool look", transforms, () -> {
            editorLook = PhotoTools.Look.values()[(editorLook.ordinal() + 1) % PhotoTools.Look.values().length];
            ((Button) transforms.getChildAt(2)).setText("Look: " + editorLook.name());
            updateEditorPreview();
        });
        LinearLayout decisions = new LinearLayout(this);
        controls.addView(decisions);
        button("Save Copy", "Save edited copy and keep the original", decisions, () -> {
            int cropChoice = editorCrop, turns = editorTurns;
            PhotoTools.Look look = editorLook;
            closeEditor();
            fullReviewLoads.execute(() -> {
                try {
                    Bitmap source = decode(uri, 2400);
                    if (source == null) throw new IllegalStateException("Original photo is unavailable");
                    PhotoTools.Frame result = editFrame(toFrame(source), turns, cropChoice, look);
                    saveDerived(fromFrame(result), "EDIT_");
                } catch (Exception error) { say("Could not edit photo: " + error.getMessage()); }
            });
        });
        button("Cancel", "Discard edit preview", decisions, this::closeEditor);
        panel.addView(controls, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        editor = panel;
        root.addView(panel, new FrameLayout.LayoutParams(-1, -1));
        int ticket = ++editorSerial;
        reviewLoads.execute(() -> {
            Bitmap bitmap = decode(uri, 900);
            if (!destroyed) runOnUiThread(() -> {
                if (editorSerial == ticket && editor != null) {
                    editorSource = bitmap;
                    updateEditorPreview();
                }
            });
        });
    }

    private PhotoTools.Frame editFrame(PhotoTools.Frame source, int turns, int cropChoice, PhotoTools.Look look) {
        PhotoTools.Frame result = source;
        for (int i = 0; i < turns; i++) result = PhotoTools.rotateRight(result);
        if (cropChoice == 1) result = PhotoTools.cropCenter(result, 1, 1);
        if (cropChoice == 2) result = PhotoTools.cropCenter(result, 4, 3);
        return PhotoTools.applyLook(result, look);
    }

    private void updateEditorPreview() {
        if (editor == null || editorSource == null) return;
        Bitmap source = editorSource;
        int turns = editorTurns, crop = editorCrop, ticket = ++editorSerial;
        PhotoTools.Look look = editorLook;
        fullReviewLoads.execute(() -> {
            try {
                Bitmap result = fromFrame(editFrame(toFrame(source), turns, crop, look));
                if (!destroyed) runOnUiThread(() -> {
                    if (editor != null && editorSerial == ticket) editorImage.setImageBitmap(result);
                });
            } catch (Exception error) { say("Edit preview unavailable"); }
        });
    }

    private void closeEditor() {
        editorSerial++;
        editorSource = null;
        if (editor != null) { root.removeView(editor); editor = null; }
        editorImage = null;
    }

    private float reviewDownX;
    private boolean reviewSwipe(MotionEvent event, int position) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            reviewDownX = event.getRawX();
            return true;
        }
        if (event.getActionMasked() == MotionEvent.ACTION_UP) {
            float delta = event.getRawX() - reviewDownX;
            if (Math.abs(delta) > dp(48)) navigateReview(position + (delta < 0 ? 1 : -1));
            return true;
        }
        return true;
    }

    private Bitmap decode(Uri uri, int maxDimension) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream input = getContentResolver().openInputStream(uri)) { BitmapFactory.decodeStream(input, null, bounds); }
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = 1;
            int largest = Math.max(bounds.outWidth, bounds.outHeight);
            while (largest / options.inSampleSize > maxDimension) options.inSampleSize *= 2;
            Bitmap bitmap;
            try (InputStream input = getContentResolver().openInputStream(uri)) {
                bitmap = BitmapFactory.decodeStream(input, null, options);
            }
            try (InputStream input = getContentResolver().openInputStream(uri)) {
                return orientBitmap(bitmap, input);
            }
        } catch (Exception e) { return null; }
    }

    private Bitmap orientBitmap(Bitmap bitmap, InputStream input) {
        if (bitmap == null || input == null) return bitmap;
        try {
            int exif = new ExifInterface(input).getAttributeInt(ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL);
            Matrix transform = new Matrix();
            switch (exif) {
                case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: transform.setScale(-1f, 1f); break;
                case ExifInterface.ORIENTATION_ROTATE_180: transform.setRotate(180f); break;
                case ExifInterface.ORIENTATION_FLIP_VERTICAL: transform.setScale(1f, -1f); break;
                case ExifInterface.ORIENTATION_TRANSPOSE:
                    transform.setRotate(90f); transform.postScale(-1f, 1f); break;
                case ExifInterface.ORIENTATION_ROTATE_90: transform.setRotate(90f); break;
                case ExifInterface.ORIENTATION_TRANSVERSE:
                    transform.setRotate(270f); transform.postScale(-1f, 1f); break;
                case ExifInterface.ORIENTATION_ROTATE_270: transform.setRotate(270f); break;
                default: return bitmap;
            }
            Bitmap upright = Bitmap.createBitmap(bitmap, 0, 0, bitmap.getWidth(), bitmap.getHeight(), transform, true);
            if (upright != bitmap) bitmap.recycle();
            return upright;
        } catch (Exception error) { return bitmap; }
    }

    private Bitmap decodeVideoThumbnail(Uri uri, int size) {
        try {
            return getContentResolver().loadThumbnail(uri, new android.util.Size(size, size), null);
        } catch (Exception providerError) {
            MediaMetadataRetriever retriever = new MediaMetadataRetriever();
            try {
                retriever.setDataSource(this, uri);
                return retriever.getScaledFrameAtTime(500_000,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC, size, size);
            } catch (Exception frameError) {
                android.util.Log.w(LOG_TAG, "Video thumbnail unavailable", frameError);
                return null;
            } finally {
                try { retriever.release(); }
                catch (java.io.IOException ignored) { }
            }
        }
    }

    private void showRecording(boolean on) {
        runOnUiThread(() -> {
            if (on) hud.setVisibility(View.GONE);
            videoButton.setText(on ? "Stop" : "Start Video");
            icon(videoButton, on ? QuickCamIcon.Shape.STOP : QuickCamIcon.Shape.RECORD);
            videoButton.setContentDescription(on ? "Stop video recording" : "Start video recording");
            pauseButton.setVisibility(on ? View.VISIBLE : View.GONE);
            pauseButton.setText(recordingPaused ? "Resume" : "Pause");
            icon(pauseButton, recordingPaused ? QuickCamIcon.Shape.PLAY : QuickCamIcon.Shape.PAUSE);
            pauseButton.setContentDescription(recordingPaused ? "Resume video recording" : "Pause video recording");
            photoButton.setEnabled(!on);
            modeButton.setEnabled(!on);
            switchButton.setEnabled(!on && frontId != null && rearId != null);
            updateCompactCaptureControls();
        });
    }

    private void showBurst(boolean on) {
        runOnUiThread(() -> {
            if (recording) return;
            if (on) hud.setVisibility(View.GONE);
            photoButton.setEnabled(!on);
            modeButton.setEnabled(!on);
            videoButton.setEnabled(!on);
            switchButton.setEnabled(!on && frontId != null && rearId != null);
            if (compactMain != null) compactMain.setEnabled(!on);
        });
    }

    private void say(String message) {
        runOnUiThread(() -> {
            if (status == null) return;
            showStatus(message);
            int ticket = ++statusSerial;
            if ("Photo saved".equals(message) || "Video saved".equals(message) ||
                    message.startsWith("Tap focus ")) {
                status.postDelayed(() -> {
                    if (active && statusSerial == ticket) showStatus("Ready");
                }, 2_500);
            }
        });
    }

    private void showStatus(String message) {
        boolean ready = "Ready".equals(message);
        status.setText(message);
        remainingCapacity.setVisibility(ready ? View.VISIBLE : View.GONE);
        statusLayout.weight = ready ? 0.8f : 1.8f;
        status.setLayoutParams(statusLayout);
    }

    private void rememberJpegSize(int bytes) {
        android.util.Size size = photoSize;
        if (size == null) return;
        long pixels = (long) size.getWidth() * size.getHeight();
        if (pixels <= 0) return;
        float sample = bytes / (float) pixels;
        float previous = jpegBytesPerPixel;
        jpegBytesPerPixel = Math.max(0.05f, Math.min(2f,
                previous > 0f ? previous * 0.8f + sample * 0.2f : sample));
        getPreferences(0).edit().putFloat("jpeg_bytes_per_pixel", jpegBytesPerPixel).apply();
    }

    private void updateCapacityEstimate() {
        if (remainingCapacity == null) return;
        try {
            long available = new StatFs(getFilesDir().getPath()).getAvailableBytes();
            long usable = Math.max(0, available - 100L * 1024 * 1024);
            android.util.Size size = photoSize;
            long pixels = size == null ? 8_000_000L : (long) size.getWidth() * size.getHeight();
            float ratio = jpegBytesPerPixel > 0f ? jpegBytesPerPixel : 0.35f;
            long photoBytes = Math.max(1_000_000L, (long) (pixels * ratio));
            long videoBitrate = (videoHeight == 720 ? 4_000_000L : 8_000_000L) +
                    (hasPermission(Manifest.permission.RECORD_AUDIO) ? 128_000L : 0);
            long videoBytesPerMinute = videoBitrate * 60 / 8 * 11 / 10;
            long photos = usable / photoBytes;
            long minutes = usable / videoBytesPerMinute;
            remainingCapacity.setText(String.format(Locale.US, "~%d photos\n~%d min video", photos, minutes));
            remainingCapacity.setContentDescription(String.format(Locale.US,
                    "Approximately %d photos or %d minutes of video remaining at current quality settings", photos, minutes));
        } catch (RuntimeException error) {
            remainingCapacity.setText("Storage unavailable");
        }
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private static long elapsedMs(long startNs, long endNs) {
        return startNs > 0 && endNs >= startNs ? (endNs - startNs) / 1_000_000 : -1;
    }
}
