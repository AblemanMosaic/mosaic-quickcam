package com.mosaic.quickcam;

import android.content.ContentResolver;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.util.AtomicFile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** Durable closed-segment journal and SAF uploader. No recorder or camera work occurs here. */
final class QuickCamLiveSegments {
    private static final class Part {
        int index;
        String state;
        long bytes;
        String sha256;
        String remoteUri;
    }

    private final File directory;
    private final AtomicFile journal;
    private final String id;
    private final int orientation;
    private final ArrayList<Part> parts = new ArrayList<>();
    private boolean recordingDone;
    private boolean localPublished;
    private boolean finalManifestVerified;
    private int manifestRevision;
    private String localUri = "";

    static QuickCamLiveSegments create(File filesDir, int orientation) throws Exception {
        String id = UUID.randomUUID().toString();
        File directory = new File(new File(filesDir, "live-video"), id);
        if (!directory.mkdirs()) throw new IOException("Cannot reserve live recording storage");
        QuickCamLiveSegments session = new QuickCamLiveSegments(directory, id, orientation);
        session.save();
        return session;
    }

    static List<QuickCamLiveSegments> recover(File filesDir) {
        ArrayList<QuickCamLiveSegments> sessions = new ArrayList<>();
        File root = new File(filesDir, "live-video");
        File[] directories = root.listFiles(File::isDirectory);
        if (directories == null) return sessions;
        for (File directory : directories) try {
            JSONObject value = new JSONObject(new String(
                    new AtomicFile(new File(directory, "journal.json")).readFully(),
                    StandardCharsets.UTF_8));
            if (value.optInt("schema") != 1 ||
                    !directory.getName().equals(value.optString("recording_id"))) continue;
            QuickCamLiveSegments session = new QuickCamLiveSegments(directory,
                    directory.getName(), value.getInt("orientation"));
            session.recordingDone = value.optBoolean("recording_done");
            session.localPublished = value.optBoolean("local_published");
            session.finalManifestVerified = value.optBoolean("final_manifest_verified");
            session.manifestRevision = value.optInt("manifest_revision");
            session.localUri = value.optString("local_uri");
            JSONArray saved = value.getJSONArray("parts");
            for (int i = 0; i < saved.length(); i++) {
                JSONObject entry = saved.getJSONObject(i);
                Part part = new Part();
                part.index = entry.getInt("index");
                part.state = entry.getString("state");
                part.bytes = entry.optLong("bytes");
                part.sha256 = entry.optString("sha256");
                part.remoteUri = entry.optString("remote_uri");
                session.parts.add(part);
            }
            sessions.add(session);
        } catch (Exception error) {
            android.util.Log.w("MosaicQuickCam", "Live video journal needs recovery", error);
        }
        return sessions;
    }

    private QuickCamLiveSegments(File directory, String id, int orientation) {
        this.directory = directory;
        this.journal = new AtomicFile(new File(directory, "journal.json"));
        this.id = id;
        this.orientation = orientation;
    }

    String id() { return id; }
    synchronized boolean isRecordingDone() { return recordingDone; }
    synchronized boolean isLocalPublished() { return localPublished; }
    synchronized Uri localOutput() { return localUri.isEmpty() ? null : Uri.parse(localUri); }
    synchronized void setLocalOutput(Uri uri) throws Exception {
        localUri = uri == null ? "" : uri.toString();
        save();
    }
    int orientation() { return orientation; }

    synchronized File reserveNext() throws Exception {
        if (recordingDone) throw new IllegalStateException("Recording already ended");
        Part part = new Part();
        part.index = parts.size();
        part.state = "WRITING";
        part.sha256 = "";
        part.remoteUri = "";
        File target = file(part.index);
        if (!target.createNewFile()) throw new IOException("Video segment already exists");
        parts.add(part);
        save();
        return target;
    }

    synchronized void closePart(int index) throws Exception {
        Part part = parts.get(index);
        if (!"WRITING".equals(part.state)) throw new IllegalStateException("Segment is not open");
        File source = file(index);
        if (!source.isFile() || source.length() == 0) throw new IOException("Video segment is empty");
        part.bytes = source.length();
        part.sha256 = sha256(source);
        part.state = "CLOSED";
        save();
    }

    synchronized void finishRecording(int lastUsedIndex) throws Exception {
        while (parts.size() > lastUsedIndex + 1) {
            Part unused = parts.remove(parts.size() - 1);
            if (!"WRITING".equals(unused.state))
                throw new IllegalStateException("Cannot discard completed segment");
            file(unused.index).delete();
        }
        for (Part part : parts) if ("WRITING".equals(part.state))
            throw new IllegalStateException("A video segment is still open");
        recordingDone = true;
        save();
    }

    synchronized List<File> usedFiles() {
        ArrayList<File> result = new ArrayList<>();
        for (Part part : parts) if (!"WRITING".equals(part.state)) result.add(file(part.index));
        return result;
    }

    synchronized void markLocalPublished() throws Exception {
        localPublished = true;
        save();
        cleanupIfSafe();
    }

    synchronized void discardEmpty() {
        if (closedCount() != 0) return;
        for (Part part : parts) file(part.index).delete();
        journal.delete();
        directory.delete();
    }

    synchronized int closedCount() {
        int count = 0;
        for (Part part : parts) if (!"WRITING".equals(part.state)) count++;
        return count;
    }

    synchronized int verifiedCount() {
        int count = 0;
        for (Part part : parts) if ("VERIFIED".equals(part.state)) count++;
        return count;
    }

    void uploadPending(ContentResolver resolver, Uri tree) throws Exception {
        QuickCamDocumentSink sink = new QuickCamDocumentSink(resolver, tree);
        for (int index = 0; index < closedCount(); index++) {
            Part part;
            synchronized (this) { part = parts.get(index); }
            if ("VERIFIED".equals(part.state)) continue;
            if ("WRITING".equals(part.state)) break;
            String name = partName(part.index);
            if ("REMOTE_PENDING".equals(part.state) && !part.remoteUri.isEmpty()) {
                try {
                    sink.waitForHash(name, part.sha256, part.bytes, 60_000);
                    synchronized (this) { part.state = "VERIFIED"; save(); }
                    uploadManifest(resolver, sink);
                    continue;
                } catch (IOException incomplete) {
                    DocumentsContract.deleteDocument(resolver, Uri.parse(part.remoteUri));
                    synchronized (this) {
                        part.remoteUri = "";
                        part.state = "CLOSED";
                        save();
                    }
                }
            }
            if (part.remoteUri.isEmpty()) {
                Uri remote = sink.create(name, "video/mp4");
                synchronized (this) { part.remoteUri = remote.toString(); part.state = "REMOTE_PENDING"; save(); }
                try (InputStream input = new FileInputStream(file(part.index));
                     OutputStream output = resolver.openOutputStream(remote, "w")) {
                    if (output == null) throw new IOException("Segment destination unavailable");
                    byte[] buffer = new byte[64 * 1024];
                    int count;
                    while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
                }
                synchronized (this) { part.state = "REMOTE_WRITTEN"; save(); }
            }
            sink.waitForHash(name, part.sha256, part.bytes, 5 * 60_000L);
            synchronized (this) { part.state = "VERIFIED"; save(); }
            uploadManifest(resolver, sink);
        }
        if (recordingDone && verifiedCount() == closedCount() && !finalManifestVerified)
            uploadManifest(resolver, sink);
        synchronized (this) { cleanupIfSafe(); }
    }

    private void uploadManifest(ContentResolver resolver, QuickCamDocumentSink sink)
            throws Exception {
        JSONObject value = new JSONObject();
        int revision;
        boolean complete;
        synchronized (this) {
        value.put("schema", 1);
        value.put("recording_id", id);
        value.put("orientation", orientation);
        complete = recordingDone && verifiedCount() == closedCount();
        value.put("complete", complete);
        JSONArray entries = new JSONArray();
        for (Part part : parts) {
            if (!"VERIFIED".equals(part.state)) continue;
            JSONObject entry = new JSONObject();
            entry.put("index", part.index);
            entry.put("name", partName(part.index));
            entry.put("bytes", part.bytes);
            entry.put("sha256", part.sha256);
            entries.put(entry);
        }
        value.put("parts", entries);
        revision = ++manifestRevision;
        save();
        }
        byte[] content = value.toString().getBytes(StandardCharsets.UTF_8);
        String name = "QC_" + id + "_manifest_" + revision + ".json";
        Uri remote = sink.create(name, "application/json");
        try (OutputStream output = resolver.openOutputStream(remote, "w")) {
            if (output == null) throw new IOException("Manifest destination unavailable");
            output.write(content);
        }
        sink.waitForHash(name, sha256(content), content.length, 5 * 60_000L);
        if (complete) synchronized (this) { finalManifestVerified = true; save(); }
    }

    private String partName(int index) {
        return String.format(Locale.US, "QC_%s_part_%04d.mp4", id, index);
    }

    private File file(int index) {
        return new File(directory, String.format(Locale.US, "part_%04d.mp4", index));
    }

    private static String sha256(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream input = new FileInputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
        }
        return hex(digest.digest());
    }

    private static String sha256(byte[] content) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        return hex(digest.digest(content));
    }

    private static String hex(byte[] digest) {
        StringBuilder value = new StringBuilder();
        for (byte one : digest) value.append(String.format(Locale.US, "%02x", one & 0xff));
        return value.toString();
    }

    private synchronized void save() throws Exception {
        JSONObject value = new JSONObject();
        value.put("schema", 1);
        value.put("recording_id", id);
        value.put("orientation", orientation);
        value.put("recording_done", recordingDone);
        value.put("local_published", localPublished);
        value.put("final_manifest_verified", finalManifestVerified);
        value.put("manifest_revision", manifestRevision);
        value.put("local_uri", localUri);
        JSONArray entries = new JSONArray();
        for (Part part : parts) {
            JSONObject entry = new JSONObject();
            entry.put("index", part.index);
            entry.put("state", part.state);
            entry.put("bytes", part.bytes);
            entry.put("sha256", part.sha256);
            entry.put("remote_uri", part.remoteUri);
            entries.put(entry);
        }
        value.put("parts", entries);
        FileOutputStream output = null;
        try {
            output = journal.startWrite();
            output.write(value.toString().getBytes(StandardCharsets.UTF_8));
            journal.finishWrite(output);
        } catch (Exception error) {
            if (output != null) journal.failWrite(output);
            throw error;
        }
    }

    private void cleanupIfSafe() {
        if (!recordingDone || !localPublished || !finalManifestVerified) return;
        for (Part part : parts) file(part.index).delete();
        journal.delete();
        directory.delete();
    }
}
