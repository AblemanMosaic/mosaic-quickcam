package com.mosaic.quickcam;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.MediaStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import java.util.zip.CRC32;

/** Portable, verified backup format. All I/O runs on a backup worker, never a camera thread. */
final class QuickCamBackup {
    private static final String PATH = "DCIM/Mosaic QuickCam";
    private static final int MANIFEST_LIMIT = 4 * 1024 * 1024;
    private final Context context;
    private final QuickCamProjects projects;
    private final ContentResolver resolver;
    private final QuickCamBackupLedger ledger;

    static final class Result {
        final int media;
        final int projects;
        final Set<String> kept;
        final Set<String> sources;
        Result(int media, int projects) { this(media, projects, null, null); }
        Result(int media, int projects, Set<String> kept) { this(media, projects, kept, null); }
        Result(int media, int projects, Set<String> kept, Set<String> sources) {
            this.media = media;
            this.projects = projects;
            this.kept = kept;
            this.sources = sources;
        }
    }

    private static final class Item {
        final String id;
        final Uri source;
        final String mime;
        final String name;
        final String mode;
        long bytes;
        long crc32;
        String sha256;
        Item(String id, Uri source, String mime, String name, String mode) {
            this.id = id;
            this.source = source;
            this.mime = mime;
            this.name = name;
            this.mode = mode;
        }
    }

    QuickCamBackup(Context context, QuickCamProjects projects) {
        this(context, projects, new QuickCamBackupLedger(context.getFilesDir()));
    }

    QuickCamBackup(Context context, QuickCamProjects projects, QuickCamBackupLedger ledger) {
        this.context = context;
        this.projects = projects;
        resolver = context.getContentResolver();
        this.ledger = ledger;
    }

    Result exportKept(Set<String> kept, OutputStream destination) throws Exception {
        if (kept.isEmpty()) throw new IOException("No Kept items to back up");
        Map<String, Item> items = new HashMap<>();
        List<QuickCamProjects.Project> selectedProjects = new ArrayList<>();
        for (String value : kept) {
            Uri uri = Uri.parse(value);
            if (QuickCamProjects.isProjectUri(uri)) {
                QuickCamProjects.Project project = projects.get(QuickCamProjects.projectId(uri));
                if (project == null) throw new IOException("A Kept project is missing");
                selectedProjects.add(project);
                for (Uri frame : project.frames) include(items, frame);
            } else include(items, uri);
        }
        if (items.isEmpty()) throw new IOException("No media to back up");
        ArrayList<Item> ordered = new ArrayList<>(items.values());
        ordered.sort((a, b) -> a.id.compareTo(b.id));
        for (Item item : ordered) {
            MessageDigest digest = sha256();
            CRC32 crc = new CRC32();
            long length = 0;
            try (InputStream input = open(item.source)) {
                byte[] buffer = new byte[64 * 1024];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    digest.update(buffer, 0, count);
                    crc.update(buffer, 0, count);
                    length += count;
                }
            }
            if (length == 0) throw new IOException("Empty source media");
            item.bytes = length;
            item.crc32 = crc.getValue();
            item.sha256 = hex(digest.digest());
            ledger.fingerprinted(item.source, item.sha256, item.bytes);
        }
        HashSet<String> sourceUris = new HashSet<>(items.keySet());
        ledger.queued(sourceUris);

        JSONObject manifest = new JSONObject();
        manifest.put("schema", 1);
        JSONArray media = new JSONArray();
        for (Item item : ordered) {
            JSONObject entry = new JSONObject();
            entry.put("id", item.id);
            entry.put("mime", item.mime);
            entry.put("name", item.name);
            entry.put("mode", item.mode);
            entry.put("bytes", item.bytes);
            entry.put("sha256", item.sha256);
            media.put(entry);
        }
        manifest.put("media", media);
        JSONArray projectEntries = new JSONArray();
        for (QuickCamProjects.Project project : selectedProjects) {
            JSONObject entry = new JSONObject();
            entry.put("id", project.id);
            entry.put("kind", project.kind);
            entry.put("title", project.title);
            entry.put("created_ms", project.createdMs);
            entry.put("frame_ms", project.frameMs);
            JSONArray frames = new JSONArray();
            for (Uri frame : project.frames) frames.put(items.get(frame.toString()).id);
            entry.put("frames", frames);
            projectEntries.put(entry);
        }
        manifest.put("projects", projectEntries);
        JSONArray selection = new JSONArray();
        for (String value : kept) {
            Uri uri = Uri.parse(value);
            selection.put(QuickCamProjects.isProjectUri(uri)
                    ? "p:" + QuickCamProjects.projectId(uri) : "m:" + items.get(value).id);
        }
        manifest.put("kept", selection);

        try {
        ZipOutputStream zip = new ZipOutputStream(destination);
        zip.putNextEntry(new ZipEntry("manifest.json"));
        zip.write(manifest.toString().getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
        for (Item item : ordered) {
            ZipEntry mediaFile = new ZipEntry("media/" + item.id);
            mediaFile.setMethod(ZipEntry.STORED);
            mediaFile.setSize(item.bytes);
            mediaFile.setCrc(item.crc32);
            zip.putNextEntry(mediaFile);
            MessageDigest digest = sha256();
            long length = 0;
            try (InputStream input = open(item.source)) {
                byte[] buffer = new byte[64 * 1024];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    zip.write(buffer, 0, count);
                    digest.update(buffer, 0, count);
                    length += count;
                }
            }
            zip.closeEntry();
            if (length != item.bytes || !hex(digest.digest()).equals(item.sha256))
                throw new IOException("Source changed during backup; discard incomplete archive");
        }
        zip.finish();
        zip.flush();
        return new Result(ordered.size(), selectedProjects.size(), null, sourceUris);
        } catch (Exception error) {
            ledger.retryableFailure(sourceUris);
            throw error;
        }
    }

    void markVerified(Result exported, Uri archive) throws Exception {
        if (exported.sources != null) ledger.verified(exported.sources, archive);
    }

    void markRetryable(Result exported) throws Exception {
        if (exported.sources != null) ledger.retryableFailure(exported.sources);
    }

    Result verify(InputStream source) throws Exception {
        ZipInputStream zip = new ZipInputStream(source);
        ZipEntry header = zip.getNextEntry();
        if (header == null || !"manifest.json".equals(header.getName()))
            throw new IOException("Not a QuickCam backup");
        ByteArrayOutputStream headerBytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[64 * 1024];
        int count;
        while ((count = zip.read(buffer)) != -1) {
            if (headerBytes.size() + count > MANIFEST_LIMIT)
                throw new IOException("Backup manifest is too large");
            headerBytes.write(buffer, 0, count);
        }
        zip.closeEntry();
        JSONObject manifest = new JSONObject(headerBytes.toString(StandardCharsets.UTF_8.name()));
        if (manifest.optInt("schema") != 1) throw new IOException("Unsupported QuickCam backup version");
        JSONArray media = manifest.getJSONArray("media");
        JSONArray projectEntries = manifest.getJSONArray("projects");
        HashSet<String> ids = new HashSet<>();
        for (int i = 0; i < media.length(); i++) {
            JSONObject item = media.getJSONObject(i);
            String id = item.getString("id");
            if (!id.matches("[0-9a-fA-F-]{36}") || !ids.add(id))
                throw new IOException("Invalid backup media ID");
            ZipEntry file = zip.getNextEntry();
            if (file == null || !("media/" + id).equals(file.getName()))
                throw new IOException("Backup media is incomplete");
            MessageDigest digest = sha256();
            long length = 0;
            long expected = item.getLong("bytes");
            if (expected <= 0) throw new IOException("Invalid backup media length");
            while ((count = zip.read(buffer)) != -1) {
                if (length > expected - count) throw new IOException("Backup media exceeds manifest length");
                digest.update(buffer, 0, count);
                length += count;
            }
            zip.closeEntry();
            if (length != expected ||
                    !hex(digest.digest()).equals(item.getString("sha256")))
                throw new IOException("Backup failed SHA-256 verification");
        }
        if (zip.getNextEntry() != null) throw new IOException("Unexpected backup data");
        for (int i = 0; i < projectEntries.length(); i++) {
            JSONArray frames = projectEntries.getJSONObject(i).getJSONArray("frames");
            for (int j = 0; j < frames.length(); j++) {
                if (!ids.contains(frames.getString(j))) throw new IOException("Project frame missing");
            }
        }
        return new Result(media.length(), projectEntries.length());
    }

    Result restore(InputStream source, Set<String> previousKept) throws Exception {
        ZipInputStream zip = new ZipInputStream(source);
        ZipEntry header = zip.getNextEntry();
        if (header == null || !"manifest.json".equals(header.getName()))
            throw new IOException("Not a QuickCam backup");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[64 * 1024];
        int count;
        while ((count = zip.read(buffer)) != -1) {
            if (bytes.size() + count > MANIFEST_LIMIT) throw new IOException("Backup manifest is too large");
            bytes.write(buffer, 0, count);
        }
        zip.closeEntry();
        JSONObject manifest = new JSONObject(bytes.toString(StandardCharsets.UTF_8.name()));
        if (manifest.optInt("schema") != 1) throw new IOException("Unsupported QuickCam backup version");
        JSONArray media = manifest.getJSONArray("media");
        JSONArray projectEntries = manifest.getJSONArray("projects");
        JSONArray kept = manifest.getJSONArray("kept");
        HashMap<String, Uri> restored = new HashMap<>();
        ArrayList<Uri> created = new ArrayList<>();
        ArrayList<String> createdProjects = new ArrayList<>();
        try {
            for (int i = 0; i < media.length(); i++) {
                JSONObject entry = media.getJSONObject(i);
                String id = entry.getString("id");
                String mime = entry.getString("mime");
                if (!id.matches("[0-9a-fA-F-]{36}") || restored.containsKey(id) ||
                        !("image/jpeg".equals(mime) || "video/mp4".equals(mime)))
                    throw new IOException("Invalid backup media entry");
                ZipEntry file = zip.getNextEntry();
                if (file == null || !("media/" + id).equals(file.getName()))
                    throw new IOException("Backup media is incomplete");
                Uri collection = "video/mp4".equals(mime) ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                        : MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
                ContentValues values = new ContentValues();
                String extension = "video/mp4".equals(mime) ? ".mp4" : ".jpg";
                values.put(MediaStore.MediaColumns.DISPLAY_NAME,
                        "RESTORED_" + System.currentTimeMillis() + "_" + i + extension);
                values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                values.put(MediaStore.MediaColumns.RELATIVE_PATH, PATH);
                values.put(MediaStore.MediaColumns.IS_PENDING, 1);
                Uri uri = resolver.insert(collection, values);
                if (uri == null) throw new IOException("Could not create restored media");
                created.add(uri);
                MessageDigest digest = sha256();
                long length = 0;
                long expected = entry.getLong("bytes");
                if (expected <= 0) throw new IOException("Invalid backup media length");
                try (OutputStream output = resolver.openOutputStream(uri, "w")) {
                    if (output == null) throw new IOException("Could not write restored media");
                    while ((count = zip.read(buffer)) != -1) {
                        if (length > expected - count)
                            throw new IOException("Backup media exceeds manifest length");
                        output.write(buffer, 0, count);
                        digest.update(buffer, 0, count);
                        length += count;
                    }
                }
                zip.closeEntry();
                if (length != expected ||
                        !hex(digest.digest()).equals(entry.getString("sha256")))
                    throw new IOException("Restored media failed SHA-256 verification");
                ContentValues publish = new ContentValues();
                publish.put(MediaStore.MediaColumns.IS_PENDING, 0);
                if (resolver.update(uri, publish, null, null) != 1)
                    throw new IOException("Could not publish restored media");
                String mode = entry.optString("mode");
                if (QuickCamProjects.SINGLE.equals(mode) || QuickCamProjects.MERGED.equals(mode))
                    projects.markPhoto(uri, mode);
                restored.put(id, uri);
            }
            if (zip.getNextEntry() != null) throw new IOException("Unexpected backup data");
            HashMap<String, Uri> restoredProjects = new HashMap<>();
            for (int i = 0; i < projectEntries.length(); i++) {
                JSONObject entry = projectEntries.getJSONObject(i);
                JSONArray frameIds = entry.getJSONArray("frames");
                ArrayList<Uri> frames = new ArrayList<>();
                for (int j = 0; j < frameIds.length(); j++) {
                    Uri frame = restored.get(frameIds.getString(j));
                    if (frame == null) throw new IOException("Project references missing frame");
                    frames.add(frame);
                }
                Uri project = projects.importBackupProject(entry.getString("kind"),
                        entry.optString("title"), entry.getLong("created_ms"),
                        entry.getInt("frame_ms"), frames);
                createdProjects.add(QuickCamProjects.projectId(project));
                restoredProjects.put(entry.getString("id"), project);
            }
            HashSet<String> resultKept = new HashSet<>(previousKept);
            for (int i = 0; i < kept.length(); i++) {
                String key = kept.getString(i);
                Uri uri = key.startsWith("p:") ? restoredProjects.get(key.substring(2))
                        : key.startsWith("m:") ? restored.get(key.substring(2)) : null;
                if (uri == null) throw new IOException("Backup Keep selection is incomplete");
                resultKept.add(uri.toString());
            }
            return new Result(media.length(), projectEntries.length(), resultKept);
        } catch (Exception error) {
            for (String id : createdProjects) try { projects.removeImportedProject(id); }
                catch (Exception ignored) { }
            for (Uri uri : created) try { resolver.delete(uri, null, null); } catch (Exception ignored) { }
            throw error;
        }
    }

    private void include(Map<String, Item> items, Uri uri) throws Exception {
        if (items.containsKey(uri.toString())) return;
        String mime = resolver.getType(uri);
        if (!"image/jpeg".equals(mime) && !"video/mp4".equals(mime))
            throw new IOException("Only QuickCam JPEG and MP4 media can be backed up");
        String name = "";
        try (Cursor cursor = resolver.query(uri,
                new String[]{MediaStore.MediaColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) name = cursor.getString(0);
        }
        items.put(uri.toString(), new Item(ledger.idFor(uri), uri, mime, name,
                projects.mediaKind(uri)));
    }

    private InputStream open(Uri uri) throws IOException {
        InputStream input = resolver.openInputStream(uri);
        if (input == null) throw new IOException("Source media is unavailable");
        return input;
    }

    private static MessageDigest sha256() throws Exception { return MessageDigest.getInstance("SHA-256"); }

    private static String hex(byte[] digest) {
        StringBuilder value = new StringBuilder(digest.length * 2);
        for (byte one : digest) value.append(String.format(Locale.US, "%02x", one & 0xff));
        return value.toString();
    }
}
