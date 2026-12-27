package com.mosaic.quickcam;

import android.content.ContentResolver;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Joins compatible closed H.264/AAC MP4 segments without transcoding. Worker thread only. */
final class QuickCamMp4Joiner {
    private static final int SAMPLE_CAPACITY = 8 * 1024 * 1024;

    static void join(ContentResolver resolver, List<File> segments, Uri output, int orientation)
            throws Exception {
        if (segments.isEmpty()) throw new IOException("No video segments to join");
        ArrayList<String> trackMimes = new ArrayList<>();
        ArrayList<MediaFormat> formats = new ArrayList<>();
        MediaExtractor first = new MediaExtractor();
        try {
            first.setDataSource(segments.get(0).getAbsolutePath());
            for (int i = 0; i < first.getTrackCount(); i++) {
                MediaFormat format = first.getTrackFormat(i);
                String mime = format.getString(MediaFormat.KEY_MIME);
                if (mime == null || !(mime.equals("video/avc") || mime.equals("audio/mp4a-latm")))
                    throw new IOException("Unsupported segment track");
                if (trackMimes.contains(mime)) throw new IOException("Duplicate segment track");
                trackMimes.add(mime);
                formats.add(format);
            }
        } finally { first.release(); }
        if (!trackMimes.contains("video/avc")) throw new IOException("No H.264 video track");
        try (ParcelFileDescriptor descriptor = resolver.openFileDescriptor(output, "w")) {
            if (descriptor == null) throw new IOException("Video destination unavailable");
            MediaMuxer muxer = new MediaMuxer(descriptor.getFileDescriptor(),
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            boolean started = false;
            try {
                for (MediaFormat format : formats) muxer.addTrack(format);
                muxer.setOrientationHint(orientation);
                muxer.start();
                started = true;
                ByteBuffer sample = ByteBuffer.allocateDirect(SAMPLE_CAPACITY);
                MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
                long offsetUs = 0;
                long[] lastPts = new long[trackMimes.size()];
                for (int i = 0; i < lastPts.length; i++) lastPts[i] = -1;
                for (File segment : segments) {
                    MediaExtractor extractor = new MediaExtractor();
                    try {
                        extractor.setDataSource(segment.getAbsolutePath());
                        Map<Integer, Integer> mapping = new HashMap<>();
                        for (int track = 0; track < extractor.getTrackCount(); track++) {
                            MediaFormat format = extractor.getTrackFormat(track);
                            String mime = format.getString(MediaFormat.KEY_MIME);
                            int destination = trackMimes.indexOf(mime);
                            if (destination < 0 || mapping.containsValue(destination))
                                throw new IOException("Segment tracks changed");
                            if (mime.startsWith("video/") &&
                                    (format.getInteger(MediaFormat.KEY_WIDTH) !=
                                            formats.get(destination).getInteger(MediaFormat.KEY_WIDTH) ||
                                     format.getInteger(MediaFormat.KEY_HEIGHT) !=
                                            formats.get(destination).getInteger(MediaFormat.KEY_HEIGHT)))
                                throw new IOException("Segment resolution changed");
                            mapping.put(track, destination);
                            extractor.selectTrack(track);
                        }
                        if (mapping.size() != trackMimes.size())
                            throw new IOException("Segment is missing a track");
                        long firstTimeUs = -1;
                        long maxRelativeUs = 0;
                        while (true) {
                            int track = extractor.getSampleTrackIndex();
                            if (track < 0) break;
                            sample.clear();
                            int size = extractor.readSampleData(sample, 0);
                            if (size < 0) break;
                            if (size >= SAMPLE_CAPACITY)
                                throw new IOException("Encoded video sample exceeds buffer");
                            long sampleTime = extractor.getSampleTime();
                            if (firstTimeUs < 0) firstTimeUs = sampleTime;
                            long relative = Math.max(0, sampleTime - firstTimeUs);
                            maxRelativeUs = Math.max(maxRelativeUs, relative);
                            int target = mapping.get(track);
                            long outputTime = Math.max(offsetUs + relative, lastPts[target] + 1);
                            int sampleFlags = extractor.getSampleFlags();
                            if ((sampleFlags & MediaExtractor.SAMPLE_FLAG_ENCRYPTED) != 0)
                                throw new IOException("Encrypted segment sample is unsupported");
                            int muxFlags = (sampleFlags & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                                    ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                            if ((sampleFlags & MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0)
                                muxFlags |= MediaCodec.BUFFER_FLAG_PARTIAL_FRAME;
                            info.set(0, size, outputTime, muxFlags);
                            sample.position(0);
                            sample.limit(size);
                            muxer.writeSampleData(target, sample, info);
                            lastPts[target] = outputTime;
                            extractor.advance();
                        }
                        if (firstTimeUs < 0) throw new IOException("Empty video segment");
                        offsetUs += maxRelativeUs + 33_333;
                    } finally { extractor.release(); }
                }
            } finally {
                if (started) muxer.stop();
                muxer.release();
            }
        }
    }
}
