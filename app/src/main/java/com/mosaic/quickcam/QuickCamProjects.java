package com.mosaic.quickcam;

import android.net.Uri;
import android.util.AtomicFile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Small, atomically saved sequence catalog. Camera effects remain in QuickCamActivity. */
final class QuickCamProjects {
    static final String SINGLE = "SINGLE";
    static final String BURST = "BURST";
    static final String INTERVAL = "INTERVAL";
    static final String STOP_MOTION = "STOP_MOTION";
    static final String MERGED = "MERGED";
    static final String ALBUM = "ALBUM";
    static final String UNCLASSIFIED = "UNCLASSIFIED";

    static final class Project {
        final String id;
        final String kind;
        final String title;
        final long createdMs;
        final int frameMs;
        final ArrayList<Uri> frames;

        Project(String id, String kind, String title, long createdMs, int frameMs, ArrayList<Uri> frames) {
            this.id = id;
            this.kind = kind;
            this.title = title;
            this.createdMs = createdMs;
            this.frameMs = frameMs;
            this.frames = frames;
        }

        Uri cover() { return frames.isEmpty() ? null : frames.get(frames.size() - 1); }
    }

    private final AtomicFile file;
    private final Map<String, Project> projects = new HashMap<>();
    private final Map<String, String> mediaModes = new HashMap<>();
    private final Set<String> memberUris = new HashSet<>();

    QuickCamProjects(File filesDir) {
        file = new AtomicFile(new File(filesDir, "quickcam-projects.json"));
        try {
            JSONObject root = new JSONObject(new String(file.readFully(), StandardCharsets.UTF_8));
            JSONArray saved = root.optJSONArray("projects");
            if (saved != null) for (int i = 0; i < saved.length(); i++) {
                JSONObject value = saved.optJSONObject(i);
                if (value == null) continue;
                String id = value.optString("id");
                String kind = value.optString("kind");
                if (id.isEmpty() || !validProjectKind(kind)) continue;
                JSONArray uris = value.optJSONArray("frames");
                ArrayList<Uri> frames = new ArrayList<>();
                if (uris != null) for (int j = 0; j < uris.length(); j++) {
                    String name = uris.optString(j);
                    if (!name.isEmpty()) frames.add(Uri.parse(name));
                }
                if (!frames.isEmpty()) projects.put(id, new Project(id, kind, value.optString("title"),
                        value.optLong("created_ms", 0), normalizeFrameMs(value.optInt("frame_ms", 250)), frames));
            }
            JSONObject modes = root.optJSONObject("media_modes");
            if (modes != null) for (java.util.Iterator<String> keys = modes.keys(); keys.hasNext();) {
                String key = keys.next();
                String kind = modes.optString(key);
                if (SINGLE.equals(kind) || MERGED.equals(kind)) mediaModes.put(key, kind);
            }
            rebuildMembers();
        } catch (java.io.FileNotFoundException absent) {
            // A new installation has no catalog.
        } catch (Exception broken) {
            android.util.Log.e("MosaicQuickCam", "Project catalog could not load; original media remains intact", broken);
        }
    }

    static Uri projectUri(String id) { return Uri.parse("quickcam-project://" + id); }
    static boolean isProjectUri(Uri uri) { return "quickcam-project".equals(uri.getScheme()); }
    static String projectId(Uri uri) { return isProjectUri(uri) ? uri.getHost() : null; }

    synchronized Project get(String id) { return copy(projects.get(id)); }

    synchronized List<Project> all() {
        ArrayList<Project> result = new ArrayList<>();
        for (Project project : projects.values()) result.add(copy(project));
        result.sort((a, b) -> Long.compare(b.createdMs, a.createdMs));
        return result;
    }

    synchronized boolean containsFrame(Uri uri) { return memberUris.contains(uri.toString()); }

    synchronized String mediaKind(Uri uri) {
        String known = mediaModes.get(uri.toString());
        if (known != null) return known;
        return UNCLASSIFIED;
    }

    synchronized void markPhoto(Uri uri, String kind) throws Exception {
        if (!SINGLE.equals(kind) && !MERGED.equals(kind)) return;
        mediaModes.put(uri.toString(), kind);
        save();
    }

    synchronized Project append(String id, String kind, Uri uri) throws Exception {
        if (!validSequenceKind(kind)) throw new IllegalArgumentException("Unknown sequence kind");
        Project old = projects.get(id);
        ArrayList<Uri> frames = old == null ? new ArrayList<>() : new ArrayList<>(old.frames);
        frames.add(uri);
        Project project = new Project(id, kind, old == null ? "" : old.title,
                old == null ? System.currentTimeMillis() : old.createdMs,
                old == null ? 250 : old.frameMs, frames);
        projects.put(id, project);
        rebuildMembers();
        save();
        return copy(project);
    }

    synchronized Project move(String id, int from, int to) throws Exception {
        Project old = require(id);
        ArrayList<Uri> frames = new ArrayList<>(old.frames);
        if (from < 0 || from >= frames.size() || to < 0 || to >= frames.size()) return copy(old);
        Uri moved = frames.remove(from);
        frames.add(to, moved);
        return replace(old, frames, old.frameMs);
    }

    synchronized Project duplicate(String id, int index) throws Exception {
        Project old = require(id);
        ArrayList<Uri> frames = new ArrayList<>(old.frames);
        if (index < 0 || index >= frames.size()) return copy(old);
        frames.add(index + 1, frames.get(index));
        return replace(old, frames, old.frameMs);
    }

    synchronized Project remove(String id, int index) throws Exception {
        Project old = require(id);
        ArrayList<Uri> frames = new ArrayList<>(old.frames);
        if (index < 0 || index >= frames.size()) return copy(old);
        frames.remove(index);
        return replace(old, frames, old.frameMs);
    }

    synchronized Project removeUri(String id, Uri uri) throws Exception {
        Project old = require(id);
        ArrayList<Uri> frames = new ArrayList<>(old.frames);
        frames.removeIf(uri::equals);
        return replace(old, frames, old.frameMs);
    }

    synchronized Project setFrameMs(String id, int millis) throws Exception {
        Project old = require(id);
        return replace(old, new ArrayList<>(old.frames), normalizeFrameMs(millis));
    }

    synchronized Project saveDraft(String id, List<Uri> frames, int frameMs) throws Exception {
        Project old = require(id);
        return replace(old, new ArrayList<>(frames), normalizeFrameMs(frameMs));
    }

    synchronized Project createAlbum(String title, Uri first, Uri second) throws Exception {
        if (first.equals(second)) throw new IllegalArgumentException("Choose two different photos");
        String id = java.util.UUID.randomUUID().toString();
        ArrayList<Uri> frames = new ArrayList<>();
        frames.add(first);
        frames.add(second);
        Project album = new Project(id, ALBUM, title.trim().isEmpty() ? "Photo Album" : title.trim(),
                System.currentTimeMillis(), 1000, frames);
        projects.put(id, album);
        rebuildMembers();
        save();
        return copy(album);
    }

    synchronized Project addToAlbum(String id, Uri uri) throws Exception {
        Project album = require(id);
        if (!ALBUM.equals(album.kind)) throw new IllegalArgumentException("Target is not an album");
        if (album.frames.contains(uri)) return copy(album);
        ArrayList<Uri> frames = new ArrayList<>(album.frames);
        frames.add(uri);
        return replace(album, frames, album.frameMs);
    }

    synchronized Uri importBackupProject(String kind, String title, long createdMs,
            int frameMs, ArrayList<Uri> frames) throws Exception {
        if (!validProjectKind(kind) || frames.isEmpty())
            throw new IllegalArgumentException("Invalid restored project");
        String id = java.util.UUID.randomUUID().toString();
        Project restored = new Project(id, kind, title, createdMs,
                normalizeFrameMs(frameMs), new ArrayList<>(frames));
        projects.put(id, restored);
        rebuildMembers();
        save();
        return projectUri(id);
    }

    synchronized void removeImportedProject(String id) throws Exception {
        if (projects.remove(id) != null) {
            rebuildMembers();
            save();
        }
    }

    private Project require(String id) {
        Project project = projects.get(id);
        if (project == null) throw new IllegalArgumentException("Project unavailable");
        return project;
    }

    private Project replace(Project old, ArrayList<Uri> frames, int frameMs) throws Exception {
        Project changed = new Project(old.id, old.kind, old.title, old.createdMs, frameMs, frames);
        if (frames.isEmpty()) projects.remove(old.id);
        else projects.put(old.id, changed);
        rebuildMembers();
        save();
        return frames.isEmpty() ? null : copy(changed);
    }

    private static Project copy(Project original) {
        return original == null ? null : new Project(original.id, original.kind, original.title, original.createdMs,
                original.frameMs, new ArrayList<>(original.frames));
    }

    private static boolean validSequenceKind(String kind) {
        return BURST.equals(kind) || INTERVAL.equals(kind) || STOP_MOTION.equals(kind);
    }

    private static boolean validProjectKind(String kind) { return validSequenceKind(kind) || ALBUM.equals(kind); }

    private static int normalizeFrameMs(int value) { return Math.max(80, Math.min(2000, value)); }

    private void rebuildMembers() {
        memberUris.clear();
        for (Project project : projects.values()) for (Uri uri : project.frames) memberUris.add(uri.toString());
    }

    private void save() throws Exception {
        JSONObject root = new JSONObject();
        root.put("schema", 1);
        JSONArray saved = new JSONArray();
        for (Project project : projects.values()) {
            JSONObject value = new JSONObject();
            value.put("id", project.id);
            value.put("kind", project.kind);
            value.put("title", project.title);
            value.put("created_ms", project.createdMs);
            value.put("frame_ms", project.frameMs);
            JSONArray frames = new JSONArray();
            for (Uri uri : project.frames) frames.put(uri.toString());
            value.put("frames", frames);
            saved.put(value);
        }
        root.put("projects", saved);
        JSONObject modes = new JSONObject();
        for (Map.Entry<String, String> entry : mediaModes.entrySet()) modes.put(entry.getKey(), entry.getValue());
        root.put("media_modes", modes);
        FileOutputStream output = null;
        try {
            output = file.startWrite();
            output.write(root.toString().getBytes(StandardCharsets.UTF_8));
            file.finishWrite(output);
        } catch (Exception error) {
            if (output != null) file.failWrite(output);
            throw error;
        }
    }
}
