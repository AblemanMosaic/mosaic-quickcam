package com.mosaic.quickcam;

import android.net.Uri;
import android.util.AtomicFile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Atomic local identity and receipt ledger. No credential or media bytes are stored here. */
final class QuickCamBackupLedger {
    private static final class Record {
        String id;
        String uri;
        String state;
        String archive;
        String sha256;
        long bytes;
        long updatedMs;
    }

    private final AtomicFile file;
    private final Map<String, Record> records = new HashMap<>();

    QuickCamBackupLedger(File filesDir) {
        file = new AtomicFile(new File(filesDir, "quickcam-backup-ledger.json"));
        try {
            JSONObject root = new JSONObject(new String(file.readFully(), StandardCharsets.UTF_8));
            if (root.optInt("schema") != 1) return;
            JSONArray saved = root.optJSONArray("records");
            if (saved != null) for (int i = 0; i < saved.length(); i++) {
                JSONObject value = saved.optJSONObject(i);
                if (value == null) continue;
                Record record = new Record();
                record.id = value.optString("id");
                record.uri = value.optString("uri");
                record.state = value.optString("state");
                record.archive = value.optString("archive");
                record.sha256 = value.optString("sha256");
                record.bytes = value.optLong("bytes");
                record.updatedMs = value.optLong("updated_ms");
                if (record.id.matches("[0-9a-fA-F-]{36}") && !record.uri.isEmpty())
                    records.put(record.uri, record);
            }
        } catch (java.io.FileNotFoundException absent) {
            // Fresh installation.
        } catch (Exception damaged) {
            android.util.Log.e("MosaicQuickCam", "Backup ledger unavailable", damaged);
        }
    }

    synchronized String published(Uri uri) throws Exception {
        return idFor(uri);
    }

    synchronized String idFor(Uri uri) throws Exception {
        String key = uri.toString();
        Record existing = records.get(key);
        if (existing != null) return existing.id;
        Record record = new Record();
        record.id = UUID.randomUUID().toString();
        record.uri = key;
        record.state = "PUBLISHED";
        record.archive = "";
        record.sha256 = "";
        record.updatedMs = System.currentTimeMillis();
        records.put(key, record);
        save();
        return record.id;
    }

    synchronized void queued(Set<String> uris) throws Exception { transition(uris, "QUEUED", null); }
    synchronized void fingerprinted(Uri uri, String sha256, long bytes) throws Exception {
        idFor(uri);
        Record record = records.get(uri.toString());
        if (!sha256.equals(record.sha256) || bytes != record.bytes) {
            record.sha256 = sha256;
            record.bytes = bytes;
            record.state = "PUBLISHED";
            record.archive = "";
            record.updatedMs = System.currentTimeMillis();
            save();
        }
    }
    synchronized void retryableFailure(Set<String> uris) throws Exception {
        transition(uris, "RETRYABLE_FAILURE", null);
    }
    synchronized void verified(Set<String> uris, Uri archive) throws Exception {
        transition(uris, "VERIFIED", archive.toString());
    }

    synchronized int count(String state) {
        int found = 0;
        for (Record record : records.values()) if (state.equals(record.state)) found++;
        return found;
    }

    private void transition(Set<String> uris, String state, String archive) throws Exception {
        for (String key : uris) {
            Record record = records.get(key);
            if (record == null) {
                idFor(Uri.parse(key));
                record = records.get(key);
            }
            record.state = state;
            if (archive != null) record.archive = archive;
            record.updatedMs = System.currentTimeMillis();
        }
        save();
    }

    private void save() throws Exception {
        JSONObject root = new JSONObject();
        root.put("schema", 1);
        JSONArray saved = new JSONArray();
        for (Record record : records.values()) {
            JSONObject entry = new JSONObject();
            entry.put("id", record.id);
            entry.put("uri", record.uri);
            entry.put("state", record.state);
            entry.put("archive", record.archive);
            entry.put("sha256", record.sha256);
            entry.put("bytes", record.bytes);
            entry.put("updated_ms", record.updatedMs);
            saved.put(entry);
        }
        root.put("records", saved);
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
