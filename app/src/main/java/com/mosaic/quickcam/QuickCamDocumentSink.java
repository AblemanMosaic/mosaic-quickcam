package com.mosaic.quickcam;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.os.SystemClock;
import android.provider.DocumentsContract;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.Locale;

/** A user-granted SAF folder. A closed write is not a remote receipt. */
final class QuickCamDocumentSink {
    private final ContentResolver resolver;
    private final Uri tree;
    private final Uri root;

    QuickCamDocumentSink(ContentResolver resolver, Uri tree) {
        this.resolver = resolver;
        this.tree = tree;
        root = DocumentsContract.buildDocumentUriUsingTree(tree,
                DocumentsContract.getTreeDocumentId(tree));
    }

    Uri create(String name, String mime) throws FileNotFoundException {
        Uri created = DocumentsContract.createDocument(resolver, root, mime, name);
        if (created == null) throw new FileNotFoundException("Backup folder cannot create a file");
        return created;
    }

    Uri waitForVerified(String name, QuickCamBackup backup, int expectedMedia,
            int expectedProjects, long timeoutMs) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        while (SystemClock.elapsedRealtime() < deadline) {
            Uri found = findReady(name);
            if (found != null) {
                try (InputStream input = resolver.openInputStream(found)) {
                    if (input != null) {
                        QuickCamBackup.Result check = backup.verify(input);
                        if (check.media != expectedMedia || check.projects != expectedProjects)
                            throw new IOException("Remote backup changed during verification");
                        return found;
                    }
                } catch (FileNotFoundException pending) {
                    // The provider may still be uploading its scratch file.
                }
            }
            Thread.sleep(1_000);
        }
        throw new IOException("Backup is awaiting provider confirmation; retry verification later");
    }

    Uri waitForHash(String name, String expectedHash, long expectedBytes,
            long timeoutMs) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        while (SystemClock.elapsedRealtime() < deadline) {
            Uri found = findReady(name);
            if (found != null) {
                try (InputStream input = resolver.openInputStream(found)) {
                    if (input != null) {
                        MessageDigest digest = MessageDigest.getInstance("SHA-256");
                        byte[] buffer = new byte[64 * 1024];
                        long length = 0;
                        int count;
                        while ((count = input.read(buffer)) != -1) {
                            if (length > expectedBytes - count)
                                throw new IOException("Remote file exceeds expected size");
                            digest.update(buffer, 0, count);
                            length += count;
                        }
                        StringBuilder hash = new StringBuilder();
                        for (byte value : digest.digest())
                            hash.append(String.format(Locale.US, "%02x", value & 0xff));
                        if (length != expectedBytes || !expectedHash.equals(hash.toString()))
                            throw new IOException("Remote file failed SHA-256 verification");
                        return found;
                    }
                } catch (FileNotFoundException pending) {
                    // The provider may still be uploading its scratch file.
                }
            }
            Thread.sleep(1_000);
        }
        throw new IOException("Remote file is awaiting provider confirmation");
    }

    Uri findReady(String name) throws Exception {
        return find(name, false);
    }

    boolean exists(String name) throws Exception { return find(name, true) != null; }

    private Uri find(String name, boolean includePending) throws Exception {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree,
                DocumentsContract.getTreeDocumentId(tree));
        String[] columns = {DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME};
        try (Cursor cursor = resolver.query(children, columns, null, null, null)) {
            if (cursor == null) return null;
            while (cursor.moveToNext()) {
                if (!name.equals(cursor.getString(1))) continue;
                String id = cursor.getString(0);
                if (id == null || (!includePending && id.startsWith("mega_cloud_drive_pending:")))
                    continue;
                return DocumentsContract.buildDocumentUriUsingTree(tree, id);
            }
        }
        return null;
    }
}
