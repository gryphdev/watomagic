package com.parishod.watomagic.workers;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import com.parishod.watomagic.botjs.AttachmentExtractor;
import com.parishod.watomagic.model.preferences.PreferencesManager;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Limpia la caché interna de adjuntos: TTL de 24 horas y tope total de 200 MB.
 * Los archivos con menos de una hora nunca se borran, para no eliminar un adjunto
 * recién resuelto.
 */
public class AttachmentCleanupWorker extends Worker {
    public static final String WORK_NAME = "attachment_cleanup_work";

    static final long TTL_MS = 24L * 60L * 60L * 1000L;
    static final long MAX_TOTAL_BYTES = 200L * 1024L * 1024L;
    static final long MIN_AGE_MS = 60L * 60L * 1000L;

    private static final String TAG = "AttachmentCleanupWorker";
    private static final long REPEAT_INTERVAL_HOURS = 6L;

    public AttachmentCleanupWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    /**
     * Schedules the periodic cleanup, but only while the attachment feature is enabled.
     * Uses unique work with KEEP, so calling it repeatedly never duplicates the job.
     */
    public static void schedule(@NonNull Context context) {
        if (!PreferencesManager.getPreferencesInstance(context)
                .isBotJsAttachmentAccessEnabled()) {
            cancel(context);
            return;
        }
        PeriodicWorkRequest request = new PeriodicWorkRequest.Builder(
                AttachmentCleanupWorker.class, REPEAT_INTERVAL_HOURS, TimeUnit.HOURS)
                .build();
        WorkManager.getInstance(context.getApplicationContext())
                .enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request);
    }

    public static void cancel(@NonNull Context context) {
        WorkManager.getInstance(context.getApplicationContext()).cancelUniqueWork(WORK_NAME);
    }

    @NonNull
    @Override
    public Result doWork() {
        try {
            // A job enqueued while the feature was on can still run after the user disabled
            // it, so the preference is the real gate.
            if (!PreferencesManager.getPreferencesInstance(getApplicationContext())
                    .isBotJsAttachmentAccessEnabled()) {
                Log.d(TAG, "Attachment access disabled; skipping cleanup");
                return Result.success();
            }

            File attachmentsDir = AttachmentExtractor.getAttachmentsDir(getApplicationContext());
            if (!attachmentsDir.exists() || !attachmentsDir.isDirectory()) {
                Log.d(TAG, "Attachments directory does not exist");
                return Result.success();
            }

            File[] storedFiles = attachmentsDir.listFiles();
            List<File> files = new ArrayList<>();
            if (storedFiles != null) {
                for (File file : storedFiles) {
                    if (file != null && file.isFile()) {
                        files.add(file);
                    }
                }
            }

            long currentTime = System.currentTimeMillis();
            List<File> toDelete = selectForDeletion(files, currentTime, TTL_MS, MAX_TOTAL_BYTES);

            int deletedCount = 0;
            long totalFreedBytes = 0;
            for (File file : toDelete) {
                long fileSize = file.length();
                if (file.delete()) {
                    deletedCount++;
                    totalFreedBytes += fileSize;
                }
            }

            Log.i(TAG, String.format("Cleanup completed: %d files deleted, %d bytes freed",
                    deletedCount, totalFreedBytes));
            return Result.success();

        } catch (Exception e) {
            Log.e(TAG, "Error during attachment cleanup", e);
            return Result.retry();
        }
    }

    /**
     * Selects the files to delete. Files younger than {@link #MIN_AGE_MS} are never
     * selected, even when the cache is over capacity. Older files are evaluated from
     * oldest to newest: expired files are removed, and then files are evicted until the
     * total size is within {@code maxTotalBytes}.
     */
    @VisibleForTesting
    @NonNull
    static List<File> selectForDeletion(@NonNull List<File> files, long now,
                                        long ttlMs, long maxTotalBytes) {
        List<File> candidates = new ArrayList<>();
        long totalBytes = 0L;

        for (File file : files) {
            if (file == null || !file.isFile()) {
                continue;
            }
            totalBytes += Math.max(0L, file.length());
            long age = now - file.lastModified();
            if (age >= MIN_AGE_MS) {
                candidates.add(file);
            }
        }

        if (candidates.isEmpty()) {
            return Collections.emptyList();
        }

        Collections.sort(candidates, new Comparator<File>() {
            @Override
            public int compare(File first, File second) {
                return Long.compare(first.lastModified(), second.lastModified());
            }
        });

        List<File> toDelete = new ArrayList<>();
        for (File file : candidates) {
            long age = now - file.lastModified();
            boolean expired = age > ttlMs;
            boolean overCapacity = totalBytes > maxTotalBytes;
            if (!expired && !overCapacity) {
                break;
            }
            toDelete.add(file);
            totalBytes -= Math.max(0L, file.length());
        }
        return toDelete;
    }
}
