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
import android.net.Uri;
import android.os.Build;
import android.service.notification.StatusBarNotification;

import androidx.core.app.NotificationCompat;

import com.parishod.watomagic.replyproviders.model.AttachmentInfo;
import com.parishod.watomagic.replyproviders.model.NotificationData;

import org.json.JSONObject;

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
    public void extractAttachments_lastMessageImageAndCaption_returnsThatImageAndCurrentCaption()
            throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        File oldFile = writeTempFile("vieja.jpg", "old-image".getBytes(StandardCharsets.UTF_8));
        byte[] newBytes = "new-image".getBytes(StandardCharsets.UTF_8);
        File newFile = writeTempFile("nueva.jpg", newBytes);

        Notification notification = buildMessagingNotificationStyle(context,
                new NotificationCompat.MessagingStyle("Yo")
                        .addMessage(imageMessage("caption vieja", 1_000L, "Juan", oldFile))
                        .addMessage(imageMessage("caption nueva", 2_000L, "Juan", newFile)),
                null);

        StatusBarNotification sbn = mock(StatusBarNotification.class);
        when(sbn.getNotification()).thenReturn(notification);
        when(sbn.getPackageName()).thenReturn("com.whatsapp");
        when(sbn.getId()).thenReturn(1);
        when(sbn.getKey()).thenReturn("0|com.whatsapp|1|null|0");
        when(sbn.getPostTime()).thenReturn(500L);

        List<AttachmentInfo> attachments =
                new AttachmentExtractor(context).extractAttachments(sbn);
        assertEquals(1, attachments.size());
        AttachmentInfo image = attachments.get(0);
        assertEquals("nueva.jpg", image.getFilename());
        assertEquals(AttachmentPolicy.Kind.IMAGE.name(), image.getKind());
        assertTrue(image.hasFile());
        assertArrayEquals(newBytes, Files.readAllBytes(new File(image.getTemporaryPath()).toPath()));

        JSONObject json = new JSONObject(BotJsEngine.BotNotificationMapper.toJson(
                new NotificationData(sbn, null, null, "", attachments, false)));
        assertEquals("caption nueva", json.getString("body"));
        assertEquals(2_000L, json.getLong("timestamp"));
    }

    @Test
    public void extractAttachments_lastMessageTextOnly_doesNotInheritPreviousImageOrExtraPicture()
            throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        File oldFile = writeTempFile("vieja.jpg", "old-image".getBytes(StandardCharsets.UTF_8));
        Bitmap stalePicture = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888);

        Notification notification = buildMessagingNotificationStyle(context,
                new NotificationCompat.MessagingStyle("Yo")
                        .addMessage(imageMessage("vieja", 1_000L, "Juan", oldFile))
                        .addMessage(new NotificationCompat.MessagingStyle.Message(
                                "sólo texto", 2_000L, "Juan")),
                stalePicture);
        StatusBarNotification sbn = mock(StatusBarNotification.class);
        when(sbn.getNotification()).thenReturn(notification);

        List<AttachmentInfo> attachments =
                new AttachmentExtractor(context).extractAttachments(sbn);
        assertTrue(attachments.isEmpty());
        stalePicture.recycle();
    }

    @Test
    public void extractAttachments_historyReturnsOnlyLastImage() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        File first = writeTempFile("primera.jpg", "1".getBytes(StandardCharsets.UTF_8));
        File second = writeTempFile("segunda.jpg", "2".getBytes(StandardCharsets.UTF_8));
        File third = writeTempFile("tercera.jpg", "3".getBytes(StandardCharsets.UTF_8));

        Notification notification = buildMessagingNotificationStyle(context,
                new NotificationCompat.MessagingStyle("Yo")
                        .addMessage(imageMessage("1", 1_000L, "Juan", first))
                        .addMessage(imageMessage("2", 2_000L, "Juan", second))
                        .addMessage(imageMessage("3", 3_000L, "Juan", third)),
                null);
        StatusBarNotification sbn = mock(StatusBarNotification.class);
        when(sbn.getNotification()).thenReturn(notification);

        List<AttachmentInfo> attachments =
                new AttachmentExtractor(context).extractAttachments(sbn);
        assertEquals(1, attachments.size());
        assertEquals("tercera.jpg", attachments.get(0).getFilename());
    }

    @Test
    public void extractAttachments_albumPreservesOrderWithoutMixingSenderOrHistory()
            throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        File oldFile = writeTempFile("vieja.jpg", "old".getBytes(StandardCharsets.UTF_8));
        File otherFile = writeTempFile("otra.jpg", "other".getBytes(StandardCharsets.UTF_8));
        File album1 = writeTempFile("album1.jpg", "a1".getBytes(StandardCharsets.UTF_8));
        File album2 = writeTempFile("album2.jpg", "a2".getBytes(StandardCharsets.UTF_8));

        Notification notification = buildMessagingNotificationStyle(context,
                new NotificationCompat.MessagingStyle("Yo")
                        .addMessage(imageMessage("vieja", 1_000L, "Juan", oldFile))
                        .addMessage(imageMessage("de Ana", 5_000L, "Ana", otherFile))
                        .addMessage(imageMessage("album 1", 5_000L, "Juan", album1))
                        .addMessage(imageMessage("album 2", 5_000L, "Juan", album2)),
                null);
        StatusBarNotification sbn = mock(StatusBarNotification.class);
        when(sbn.getNotification()).thenReturn(notification);

        List<AttachmentInfo> attachments =
                new AttachmentExtractor(context).extractAttachments(sbn);
        assertEquals(2, attachments.size());
        assertEquals("album1.jpg", attachments.get(0).getFilename());
        assertEquals("album2.jpg", attachments.get(1).getFilename());
    }

    @Test
    public void extractAttachments_currentMessageWithoutDataUri_doesNotUseEarlierAlbumImage()
            throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        File albumImage = writeTempFile("album.jpg", "a".getBytes(StandardCharsets.UTF_8));

        Notification notification = buildMessagingNotificationStyle(context,
                new NotificationCompat.MessagingStyle("Yo")
                        .addMessage(imageMessage("foto", 5_000L, "Juan", albumImage))
                        .addMessage(new NotificationCompat.MessagingStyle.Message(
                                "sólo texto mismo ts", 5_000L, "Juan")),
                null);
        StatusBarNotification sbn = mock(StatusBarNotification.class);
        when(sbn.getNotification()).thenReturn(notification);

        List<AttachmentInfo> attachments =
                new AttachmentExtractor(context).extractAttachments(sbn);
        assertTrue(attachments.isEmpty());
    }

    @Test
    public void extractAttachments_extraPictureMatchingLargeIconIsIgnored() {
        Bitmap largeIcon = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888);
        Notification notification = new NotificationCompat.Builder(
                RuntimeEnvironment.getApplication(), "test")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Test")
                .setLargeIcon(largeIcon)
                .build();
        notification.extras.putParcelable(NotificationCompat.EXTRA_PICTURE, largeIcon);

        StatusBarNotification sbn = mock(StatusBarNotification.class);
        when(sbn.getNotification()).thenReturn(notification);

        AttachmentExtractor extractor = new AttachmentExtractor(RuntimeEnvironment.getApplication());
        assertTrue(extractor.extractAttachments(sbn).isEmpty());
        largeIcon.recycle();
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

    private File writeTempFile(String name, byte[] bytes) throws Exception {
        File file = temporaryFolder.newFile(name);
        Files.write(file.toPath(), bytes);
        return file;
    }

    private static NotificationCompat.MessagingStyle.Message imageMessage(
            String text, long timestamp, String sender, File file) {
        return new NotificationCompat.MessagingStyle.Message(text, timestamp, sender)
                .setData("image/jpeg", Uri.fromFile(file));
    }

    private static Notification buildMessagingNotificationStyle(
            Context context, NotificationCompat.MessagingStyle style, Bitmap extraPicture) {
        Notification notification = new NotificationCompat.Builder(context, "test")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Chat")
                .setStyle(style)
                .build();
        if (extraPicture != null) {
            notification.extras.putParcelable(NotificationCompat.EXTRA_PICTURE, extraPicture);
        }
        return notification;
    }

}
