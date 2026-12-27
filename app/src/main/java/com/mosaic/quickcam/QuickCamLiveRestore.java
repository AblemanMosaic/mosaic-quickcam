package com.mosaic.quickcam;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.os.StatFs;
import android.provider.DocumentsContract;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reassembles one complete, hash-verified live recording from a selected SAF tree. */
final class QuickCamLiveRestore {
    private static final Pattern MANIFEST = Pattern.compile(
            "QC_([0-9a-f-]{36})_manifest_([1-9][0-9]*)\\.json");
    private static final long MAX_MANIFEST_BYTES = 1_048_576;

    private static final class Candidate {
        final String name;
        final long modified;
        final int revision;
        Candidate(String name, long modified, int revision) {
            this.name = name;
            this.modified = modified;
            this.revision = revision;
        }
    }

    static final class Result {
        final String recordingId;
        final int parts;
        final long bytes;

        Result(String recordingId, int parts, long bytes) {
            this.recordingId = recordingId;
            this.parts = parts;
            this.bytes = bytes;
        }
    }

    static Result restoreLatest(ContentResolver resolver, Uri tree, File cacheDir,
            Uri pendingOutput) throws Exception {
        QuickCamDocumentSink sink = new QuickCamDocumentSink(resolver, tree);
        String name = latestManifestName(resolver, tree, sink);
        if (name == null) throw new IOException("No complete live video is in this folder");
        Uri manifestUri = sink.findReady(name);
        if (manifestUri == null) throw new IOException("The live video manifest is still pending");
        JSONObject manifest;
        try (InputStream input = resolver.openInputStream(manifestUri)) {
            manifest = new JSONObject(new String(readBounded(input, MAX_MANIFEST_BYTES),
                    StandardCharsets.UTF_8));
        }
        if (manifest.optInt("schema") != 1 || !manifest.optBoolean("complete"))
            throw new IOException("The live recording is incomplete");
        String id = manifest.optString("recording_id");
        Matcher match = MANIFEST.matcher(name);
        if (!match.matches() || !match.group(1).equals(id))
            throw new IOException("The live recording ID does not match its manifest");
        JSONArray entries = manifest.getJSONArray("parts");
        if (entries.length() == 0 || entries.length() > 10_000)
            throw new IOException("Invalid live recording segment count");
        long total = 0;
        for (int index = 0; index < entries.length(); index++) {
            JSONObject entry = entries.getJSONObject(index);
            if (entry.getInt("index") != index ||
                    !entry.getString("name").equals(String.format(Locale.US,
                            "QC_%s_part_%04d.mp4", id, index)) ||
                    entry.getString("sha256").length() != 64 || entry.getLong("bytes") <= 0)
                throw new IOException("Invalid live recording segment manifest");
            total = Math.addExact(total, entry.getLong("bytes"));
        }
        if (new StatFs(cacheDir.getPath()).getAvailableBytes() < total + 128L * 1024 * 1024)
            throw new IOException("More free storage is needed to restore this video");
        File directory = new File(cacheDir, "live-restore-" + id);
        if (!directory.mkdir()) throw new IOException("Cannot reserve video restore storage");
        ArrayList<File> parts = new ArrayList<>();
        try {
            for (int index = 0; index < entries.length(); index++) {
                JSONObject entry = entries.getJSONObject(index);
                String partName = entry.getString("name");
                Uri partUri = sink.findReady(partName);
                if (partUri == null) throw new IOException("Missing segment " + (index + 1));
                File local = new File(directory, String.format(Locale.US, "part_%04d.mp4", index));
                copyVerified(resolver, partUri, local, entry.getLong("bytes"),
                        entry.getString("sha256"));
                parts.add(local);
            }
            if (parts.size() == 1) {
                try (InputStream input = new java.io.FileInputStream(parts.get(0));
                     java.io.OutputStream output = resolver.openOutputStream(pendingOutput, "w")) {
                    if (output == null) throw new IOException("Video destination unavailable");
                    byte[] buffer = new byte[64 * 1024];
                    int count;
                    while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
                }
            } else QuickCamMp4Joiner.join(resolver, parts, pendingOutput,
                    manifest.getInt("orientation"));
            return new Result(id, parts.size(), total);
        } finally {
            for (File part : parts) part.delete();
            directory.delete();
        }
    }

    private static String latestManifestName(ContentResolver resolver, Uri tree,
            QuickCamDocumentSink sink) throws Exception {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree,
                DocumentsContract.getTreeDocumentId(tree));
        String[] columns = {DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED};
        ArrayList<Candidate> candidates = new ArrayList<>();
        try (Cursor cursor = resolver.query(children, columns, null, null, null)) {
            if (cursor == null) throw new IOException("Cannot list backup folder");
            while (cursor.moveToNext()) {
                String name = cursor.getString(0);
                Matcher match = MANIFEST.matcher(name == null ? "" : name);
                if (!match.matches()) continue;
                long modified = cursor.isNull(1) ? 0 : cursor.getLong(1);
                int current = Integer.parseInt(match.group(2));
                candidates.add(new Candidate(name, modified, current));
            }
        }
        candidates.sort((left, right) -> {
            int byTime = Long.compare(right.modified, left.modified);
            return byTime != 0 ? byTime : Integer.compare(right.revision, left.revision);
        });
        for (Candidate candidate : candidates) {
            Uri ready = sink.findReady(candidate.name);
            if (ready == null) continue;
            try (InputStream input = resolver.openInputStream(ready)) {
                JSONObject manifest = new JSONObject(new String(readBounded(input, MAX_MANIFEST_BYTES),
                        StandardCharsets.UTF_8));
                if (manifest.optBoolean("complete")) return candidate.name;
            }
        }
        return null;
    }

    private static void copyVerified(ContentResolver resolver, Uri source, File target,
            long expectedBytes, String expectedHash) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        long length = 0;
        try (InputStream input = resolver.openInputStream(source);
             FileOutputStream output = new FileOutputStream(target)) {
            if (input == null) throw new IOException("Cannot read live video segment");
            byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (length > expectedBytes - count) throw new IOException("Segment exceeds manifest size");
                output.write(buffer, 0, count);
                digest.update(buffer, 0, count);
                length += count;
            }
        }
        if (length != expectedBytes || !expectedHash.equals(hex(digest.digest())))
            throw new IOException("Live video segment failed hash verification");
    }

    private static byte[] readBounded(InputStream input, long maximum) throws Exception {
        if (input == null) throw new IOException("Cannot read live recording manifest");
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (result.size() > maximum - count) throw new IOException("Manifest is too large");
            result.write(buffer, 0, count);
        }
        return result.toByteArray();
    }

    private static String hex(byte[] digest) {
        StringBuilder value = new StringBuilder();
        for (byte one : digest) value.append(String.format(Locale.US, "%02x", one & 0xff));
        return value.toString();
    }
}
