package com.parishod.watomagic.workers;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.RandomAccessFile;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Pruebas de la selección de archivos a borrar: TTL, tope total y protección
 * de archivos recién creados.
 */
public class AttachmentCleanupWorkerTest {

    private static final long MINUTE_MS = 60L * 1000L;
    private static final long HOUR_MS = 60L * MINUTE_MS;
    private static final long MB = 1024L * 1024L;
    private static final long NOW = 1_700_000_000_000L;

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void limits_matchPlan() {
        assertEquals(24L * HOUR_MS, AttachmentCleanupWorker.TTL_MS);
        assertEquals(200L * MB, AttachmentCleanupWorker.MAX_TOTAL_BYTES);
        assertEquals(HOUR_MS, AttachmentCleanupWorker.MIN_AGE_MS);
    }

    @Test
    public void selectForDeletion_emptyListReturnsEmpty() {
        List<File> result = AttachmentCleanupWorker.selectForDeletion(
                Collections.emptyList(), NOW, AttachmentCleanupWorker.TTL_MS,
                AttachmentCleanupWorker.MAX_TOTAL_BYTES);

        assertTrue(result.isEmpty());
    }

    @Test
    public void selectForDeletion_deletesOnlyExpiredFiles() throws Exception {
        File expired = createFile("expired.bin", 32L, 25L * HOUR_MS);
        File fresh = createFile("fresh.bin", 32L, 2L * HOUR_MS);

        List<File> result = AttachmentCleanupWorker.selectForDeletion(
                Arrays.asList(expired, fresh), NOW, AttachmentCleanupWorker.TTL_MS,
                AttachmentCleanupWorker.MAX_TOTAL_BYTES);

        assertEquals(Collections.singletonList(expired), result);
    }

    @Test
    public void selectForDeletion_evictsOldestUntilUnderTotalCap() throws Exception {
        // Se usa un tope pequeño para no crear archivos grandes; el tope real de 200 MB
        // se verifica en limits_matchPlan y la lógica es la misma.
        File oldest = createFile("oldest.bin", 120L, 5L * HOUR_MS);
        File middle = createFile("middle.bin", 120L, 4L * HOUR_MS);
        File newest = createFile("newest.bin", 120L, 3L * HOUR_MS);

        List<File> result = AttachmentCleanupWorker.selectForDeletion(
                Arrays.asList(newest, oldest, middle), NOW, AttachmentCleanupWorker.TTL_MS, 200L);

        assertEquals(Arrays.asList(oldest, middle), result);
    }

    @Test
    public void selectForDeletion_neverDeletesFilesYoungerThanOneHour() throws Exception {
        File old = createFile("old.bin", 50L, 2L * HOUR_MS);
        File recent = createFile("recent.bin", 300L, 30L * MINUTE_MS);

        List<File> result = AttachmentCleanupWorker.selectForDeletion(
                Arrays.asList(old, recent), NOW, AttachmentCleanupWorker.TTL_MS, 200L);

        // El archivo reciente queda protegido aunque el total siga por encima del tope.
        assertEquals(Collections.singletonList(old), result);
    }

    @Test
    public void selectForDeletion_protectedFileAloneIsNotDeleted() throws Exception {
        File recent = createFile("recent.bin", 300L, 30L * MINUTE_MS);

        List<File> result = AttachmentCleanupWorker.selectForDeletion(
                Collections.singletonList(recent), NOW, AttachmentCleanupWorker.TTL_MS, 200L);

        assertTrue(result.isEmpty());
    }

    @Test
    public void selectForDeletion_ignoresDirectories() throws Exception {
        File directory = temporaryFolder.newFolder("nested");

        List<File> result = AttachmentCleanupWorker.selectForDeletion(
                Collections.singletonList(directory), NOW, 0L, 0L);

        assertTrue(result.isEmpty());
    }

    private File createFile(String name, long sizeBytes, long ageMs) throws Exception {
        File file = temporaryFolder.newFile(name);
        try (RandomAccessFile randomAccessFile = new RandomAccessFile(file, "rw")) {
            randomAccessFile.setLength(sizeBytes);
        }
        assertTrue(file.setLastModified(NOW - ageMs));
        return file;
    }
}
