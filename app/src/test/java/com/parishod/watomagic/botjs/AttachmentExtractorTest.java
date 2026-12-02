package com.parishod.watomagic.botjs;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.service.notification.StatusBarNotification;

import androidx.core.app.NotificationCompat;

import com.parishod.watomagic.replyproviders.model.AttachmentInfo;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class AttachmentExtractorTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Before
    public void setUp() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = RuntimeEnvironment.getApplication()
                    .getSystemService(NotificationManager.class);
            nm.createNotificationChannel(
                    new NotificationChannel("test", "Test", NotificationManager.IMPORTANCE_DEFAULT));
        }
    }

    @Test
    public void attachmentsDir_isInsideInternalCache() {
        Context context = RuntimeEnvironment.getApplication();

        File attachmentsDir = AttachmentExtractor.getAttachmentsDir(context);

        assertEquals(new File(context.getCacheDir(), AttachmentExtractor.ATTACHMENTS_DIR_NAME),
                attachmentsDir);
    }

    @Test
    public void constructor_doesNoDiskWork() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        File legacyDir = new File(context.getExternalFilesDir(null),
                AttachmentExtractor.ATTACHMENTS_DIR_NAME);
        assertTrue(legacyDir.mkdirs() || legacyDir.isDirectory());
        File legacyFile = new File(legacyDir, "legacy.bin");
        assertTrue(legacyFile.createNewFile());

        new AttachmentExtractor(context);

        // The constructor must stay cheap; the legacy folder only disappears
        // once the extractor is prepared on a worker thread.
        assertTrue(legacyFile.exists());
        assertTrue(legacyDir.exists());
    }

    @Test
    public void ensurePrepared_removesLegacyExternalAttachmentsDir() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        File legacyDir = new File(context.getExternalFilesDir(null),
                AttachmentExtractor.ATTACHMENTS_DIR_NAME);
        assertTrue(legacyDir.mkdirs() || legacyDir.isDirectory());
        File legacyFile = new File(legacyDir, "legacy.bin");
        assertTrue(legacyFile.createNewFile());

        new AttachmentExtractor(context).ensurePrepared();

        assertFalse(legacyDir.exists());
    }

    @Test
    public void calculateInSampleSize_simulatedHugeBitmap() {
        // 8000x6000 bounds: sampling by 4 keeps 2000x1500, which is enough for a
        // 200 px thumbnail while avoiding the ~192 MB full-resolution allocation.
        assertEquals(4, AttachmentExtractor.calculateInSampleSize(8000, 6000, 1024, 1024));
        assertEquals(8, AttachmentExtractor.calculateInSampleSize(16000, 12000, 1024, 1024));
        // Below the requested bound nothing is downsampled.
        assertEquals(1, AttachmentExtractor.calculateInSampleSize(800, 600, 1024, 1024));
        // Invalid bounds never crash.
        assertEquals(1, AttachmentExtractor.calculateInSampleSize(0, 0, 1024, 1024));
        assertEquals(1, AttachmentExtractor.calculateInSampleSize(8000, 6000, 0, 0));
    }

    @Test
    public void isDuplicateBitmap_sameReference() {
        Bitmap bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888);
        List<Bitmap> seen = new ArrayList<>();
        seen.add(bitmap);
        assertTrue(AttachmentExtractor.isDuplicateBitmap(bitmap, seen));
        bitmap.recycle();
    }

    @Test
    public void isDuplicateBitmap_sameContent() {
        Bitmap first = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888);
        Bitmap second = first.copy(Bitmap.Config.ARGB_8888, false);
        List<Bitmap> seen = new ArrayList<>();
        seen.add(first);
        assertTrue(AttachmentExtractor.isDuplicateBitmap(second, seen));
        second.recycle();
        first.recycle();
    }

    @Test
    public void isDuplicateBitmap_differentContent() {
        Bitmap first = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888);
        Bitmap second = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888);
        List<Bitmap> seen = new ArrayList<>();
        seen.add(first);
        assertFalse(AttachmentExtractor.isDuplicateBitmap(second, seen));
        second.recycle();
        first.recycle();
    }

    @Test
    public void extractAttachments_ignoresLargeIcon() {
        Bitmap avatar = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888);
        Notification notification = new Notification.Builder(RuntimeEnvironment.getApplication(), "test")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Test")
                .setLargeIcon(Icon.createWithBitmap(avatar))
                .build();

        StatusBarNotification sbn = mock(StatusBarNotification.class);
        when(sbn.getNotification()).thenReturn(notification);

        AttachmentExtractor extractor = new AttachmentExtractor(RuntimeEnvironment.getApplication());
        assertTrue(extractor.extractAttachments(sbn).isEmpty());

        avatar.recycle();
    }

    @Test
    public void extractAttachments_deduplicatesPictureAndBigPicture() {
        Bitmap shared = Bitmap.createBitmap(6, 6, Bitmap.Config.ARGB_8888);
        Notification notification = new NotificationCompat.Builder(RuntimeEnvironment.getApplication(), "test")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Test")
                .setStyle(new NotificationCompat.BigPictureStyle()
                        .bigPicture(shared)
                        .setBigContentTitle("Image"))
                .build();
        // BigPictureStyle ya escribe EXTRA_PICTURE; duplicar para probar deduplicación
        notification.extras.putParcelable(NotificationCompat.EXTRA_PICTURE, shared);

        StatusBarNotification sbn = mock(StatusBarNotification.class);
        when(sbn.getNotification()).thenReturn(notification);

        AttachmentExtractor extractor = new AttachmentExtractor(RuntimeEnvironment.getApplication());
        assertEquals(1, extractor.extractAttachments(sbn).size());

        shared.recycle();
    }

    @Test
    public void saveBinaryStream_copiesPdfBytesWithoutThumbnail() throws Exception {
        byte[] pdfBytes = "%PDF-1.4\n1 0 obj\n<< /Type /Catalog >>\nendobj\n%%EOF\n"
                .getBytes(StandardCharsets.US_ASCII);

        AttachmentInfo info = AttachmentExtractor.saveBinaryStream(
                new ByteArrayInputStream(pdfBytes),
                "Informe final.pdf",
                "application/pdf",
                20L * AttachmentPolicy.MB,
                temporaryFolder.getRoot());

        assertNotNull(info);
        assertEquals("application/pdf", info.getMimeType());
        assertEquals(AttachmentPolicy.Kind.DOCUMENT.name(), info.getKind());
        assertEquals("pdf", info.getExtension());
        assertEquals("Informe final.pdf", info.getFilename());
        assertEquals("notification", info.getSource());
        assertEquals(pdfBytes.length, info.getSize());
        assertNull(info.getThumbnailBase64());
        assertTrue(info.hasFile());

        byte[] written = Files.readAllBytes(new File(info.getTemporaryPath()).toPath());
        assertArrayEquals(pdfBytes, written);
    }

    @Test
    public void saveBinaryStream_rejectsFileAboveLimit() throws Exception {
        byte[] bytes = new byte[4096];

        AttachmentInfo info = AttachmentExtractor.saveBinaryStream(
                new ByteArrayInputStream(bytes),
                "grande.pdf",
                "application/pdf",
                1024L,
                temporaryFolder.getRoot());

        assertNull(info);
        File[] stored = temporaryFolder.getRoot().listFiles();
        assertTrue(stored == null || stored.length == 0);
    }

    @Test
    public void saveBinaryStream_unknownMimeUsesFilenameExtension() throws Exception {
        byte[] pdfBytes = "%PDF-1.4\n%%EOF\n".getBytes(StandardCharsets.US_ASCII);

        AttachmentInfo info = AttachmentExtractor.saveBinaryStream(
                new ByteArrayInputStream(pdfBytes),
                "informe.pdf",
                "application/x-pdf",
                20L * AttachmentPolicy.MB,
                temporaryFolder.getRoot());

        assertNotNull(info);
        assertEquals("application/pdf", info.getMimeType());
        assertEquals("pdf", info.getExtension());
        assertEquals(AttachmentPolicy.Kind.DOCUMENT.name(), info.getKind());
    }

    @Test
    public void saveBinaryStream_filenameAndDiskExtensionStayConsistent() throws Exception {
        byte[] pdfBytes = "%PDF-1.4\n%%EOF\n".getBytes(StandardCharsets.US_ASCII);

        AttachmentInfo info = AttachmentExtractor.saveBinaryStream(
                new ByteArrayInputStream(pdfBytes),
                "notas.txt",
                "application/pdf",
                20L * AttachmentPolicy.MB,
                temporaryFolder.getRoot());

        assertNotNull(info);
        assertEquals("pdf", info.getExtension());
        assertEquals("notas.pdf", info.getFilename());
        String onDisk = new File(info.getTemporaryPath()).getName();
        assertEquals(info.getId() + "." + info.getExtension(), onDisk);
        assertTrue(onDisk.endsWith("." + info.getExtension()));
    }

    @Test
    public void attachmentId_emptyOrPartialDoesNotResolve() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        File dir = AttachmentExtractor.getAttachmentsDir(context);
        AttachmentInfo info = AttachmentExtractor.saveBinaryStream(
                new ByteArrayInputStream("hola".getBytes(StandardCharsets.UTF_8)),
                "nota.txt",
                "text/plain",
                AttachmentPolicy.MB,
                dir);
        assertNotNull(info);

        AttachmentExtractor extractor = new AttachmentExtractor(context);
        String partialId = info.getId().substring(0, 8);

        assertEquals(info.getTemporaryPath(), extractor.getAttachmentPath(info.getId()));
        assertNull(extractor.getAttachmentPath(""));
        assertNull(extractor.getAttachmentPath("   "));
        assertNull(extractor.getAttachmentPath(null));
        assertNull(extractor.getAttachmentPath(partialId));

        assertFalse(extractor.deleteAttachment(partialId));
        assertFalse(extractor.deleteAttachment(""));
        assertTrue(extractor.deleteAttachment(info.getId()));
    }

}
