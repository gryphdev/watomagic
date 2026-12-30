package com.parishod.watomagic.botjs;

import android.app.Notification;
import android.content.ContentResolver;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Bundle;
import android.os.Parcelable;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.service.notification.StatusBarNotification;
import android.util.Base64;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.core.app.NotificationCompat;

import com.parishod.watomagic.replyproviders.model.AttachmentInfo;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Extrae adjuntos de notificaciones y los guarda como archivos temporales.
 * Las imágenes mantienen la ruta de decode + thumbnail; el resto de los tipos
 * se copian byte a byte sin recompresión.
 */
public class AttachmentExtractor {
    private static final String TAG = "AttachmentExtractor";
    private static final int THUMBNAIL_MAX_SIZE = 200; // 200x200px
    /**
     * Upper bound for the bitmap decoded only to build a thumbnail. Keeps the
     * transient allocation around 4 MB instead of the full-resolution image.
     */
    @VisibleForTesting
    static final int THUMBNAIL_DECODE_MAX_SIZE = 1024;
    private static final int BUFFER_SIZE = 8192;
    public static final String ATTACHMENTS_DIR_NAME = "bot_attachments";
    private static final String SOURCE_NOTIFICATION = "notification";
    private static final Pattern ATTACHMENT_ID_PATTERN = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    /**
     * @deprecated el tope depende del tipo; usar {@link AttachmentPolicy#getMaxBytes(AttachmentPolicy.Kind)}.
     */
    @Deprecated
    private static final long MAX_FILE_SIZE = AttachmentPolicy.getMaxBytes(AttachmentPolicy.Kind.IMAGE);

    private final Context context;
    private final File attachmentsDir;
    private volatile boolean prepared;

    /**
     * Cheap constructor: only keeps the application context and computes the
     * directory path. Preference loading, legacy cleanup and directory creation
     * are deferred to {@link #ensurePrepared()} so callers can build the extractor
     * on the main thread without triggering disk I/O or an ANR.
     */
    public AttachmentExtractor(@NonNull Context context) {
        this.context = context.getApplicationContext();
        this.attachmentsDir = getAttachmentsDir(this.context);
    }

    /**
     * Performs the one-time setup that used to live in the constructor. Reads
     * preferences, removes the legacy external folder and creates the cache
     * directory. Always call it from a worker thread; it is idempotent.
     */
    @VisibleForTesting
    void ensurePrepared() {
        if (prepared) {
            return;
        }
        synchronized (this) {
            if (prepared) {
                return;
            }
            AttachmentPolicy.applyAttachmentLimits(context);
            migrateLegacyAttachmentsDir(context);
            if (!attachmentsDir.exists() && !attachmentsDir.mkdirs()
                    && !attachmentsDir.isDirectory()) {
                Log.w(TAG, "Could not create attachments directory");
            }
            prepared = true;
        }
    }

    /**
     * Attachments live in the internal cache so they never touch external storage.
     */
    @NonNull
    public static File getAttachmentsDir(@NonNull Context context) {
        return new File(context.getApplicationContext().getCacheDir(), ATTACHMENTS_DIR_NAME);
    }

    /**
     * Best-effort removal of the old external attachments folder. Only that folder is
     * deleted and the old location is never used again.
     */
    private static void migrateLegacyAttachmentsDir(@NonNull Context context) {
        try {
            File externalDir = context.getExternalFilesDir(null);
            if (externalDir == null) {
                return;
            }
            File legacyDir = new File(externalDir, ATTACHMENTS_DIR_NAME);
            if (!legacyDir.exists()) {
                return;
            }
            if (!deleteRecursively(legacyDir)) {
                Log.w(TAG, "Could not fully remove legacy attachments directory");
            }
        } catch (Exception ignored) {
            Log.d(TAG, "Legacy attachments cleanup skipped");
        }
    }

    private static boolean deleteRecursively(@NonNull File file) {
        File[] children = file.listFiles();
        boolean deleted = true;
        if (children != null) {
            for (File child : children) {
                deleted &= deleteRecursively(child);
            }
        }
        return file.delete() && deleted;
    }

    /**
     * Extrae los adjuntos del mensaje actual de una notificación.
     *
     * <p>Con {@code MessagingStyle} sólo se usan los adjuntos del mensaje actual (y de su
     * álbum con el mismo timestamp/remitente); nunca se heredan imágenes del historial ni
     * se mira {@code EXTRA_PICTURE}. Sin {@code MessagingStyle} se mantiene el fallback a
     * {@code EXTRA_PICTURE}, descartando bitmaps que coincidan con iconos/avatares.</p>
     */
    @NonNull
    public List<AttachmentInfo> extractAttachments(@NonNull StatusBarNotification sbn) {
        ensurePrepared();
        List<AttachmentInfo> attachments = new ArrayList<>();
        List<Bitmap> seenBitmaps = new ArrayList<>();

        try {
            Notification notification = sbn.getNotification();
            NotificationCompat.MessagingStyle messagingStyle =
                    NotificationMessageSelector.extractMessagingStyle(notification);

            if (messagingStyle != null) {
                // Cualquier MessagingStyle manda: EXTRA_PICTURE puede ser una imagen vieja.
                attachments.addAll(extractFromMessagingStyle(messagingStyle));
            } else if (!hasRawMessagingMessages(notification)) {
                // Fallback BigPictureStyle/EXTRA_PICTURE sólo sin MessagingStyle.
                Bitmap picture = extractFromExtraPicture(sbn);
                if (picture != null
                        && !isIconBitmap(context, sbn, picture)
                        && !isDuplicateBitmap(picture, seenBitmaps)) {
                    AttachmentInfo info = saveBitmap(picture, "image/jpeg", AttachmentInfo.SourceType.BITMAP);
                    if (info != null) {
                        attachments.add(info);
                        seenBitmaps.add(picture);
                    }
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Error extracting attachments", e);
        }

        return attachments;
    }

    @VisibleForTesting
    static boolean isDuplicateBitmap(@NonNull Bitmap candidate, @NonNull List<Bitmap> seen) {
        for (Bitmap existing : seen) {
            if (existing == candidate || existing.sameAs(candidate)) {
                return true;
            }
        }
        return false;
    }

    @Nullable
    private Bitmap extractFromExtraPicture(@NonNull StatusBarNotification sbn) {
        try {
            Object picture = sbn.getNotification().extras.get(NotificationCompat.EXTRA_PICTURE);
            if (picture instanceof Bitmap) {
                return (Bitmap) picture;
            }
        } catch (Exception e) {
            Log.d(TAG, "No EXTRA_PICTURE found", e);
        }
        return null;
    }

    private static boolean hasRawMessagingMessages(@Nullable Notification notification) {
        if (notification == null || notification.extras == null) {
            return false;
        }
        try {
            Parcelable[] rawMessages =
                    notification.extras.getParcelableArray(NotificationCompat.EXTRA_MESSAGES);
            return rawMessages != null && rawMessages.length > 0;
        } catch (Exception e) {
            // Ante duda, tratar como notificación de mensajería y no usar EXTRA_PICTURE.
            return true;
        }
    }

    /**
     * Evita adjuntar como imagen un bitmap que en realidad es el icono/avatar de la
     * notificación (largeIcon, smallIcon o variantes).
     */
    private static boolean isIconBitmap(
            @NonNull Context context,
            @NonNull StatusBarNotification sbn,
            @NonNull Bitmap picture) {
        try {
            Notification notification = sbn.getNotification();
            if (notification == null) {
                return true;
            }
            Bitmap largeIconBitmap = asBitmap(context, notification.getLargeIcon());
            if (largeIconBitmap != null && isSameBitmap(largeIconBitmap, picture)) {
                return true;
            }
            Bundle extras = notification.extras;
            if (extras == null) {
                return false;
            }
            String[] iconKeys = {
                    NotificationCompat.EXTRA_LARGE_ICON,
                    NotificationCompat.EXTRA_LARGE_ICON_BIG,
                    NotificationCompat.EXTRA_SMALL_ICON
            };
            for (String key : iconKeys) {
                Bitmap iconBitmap = asBitmap(context, extras.get(key));
                if (iconBitmap != null && isSameBitmap(iconBitmap, picture)) {
                    return true;
                }
            }
            return false;
        } catch (Exception e) {
            Log.d(TAG, "Could not compare EXTRA_PICTURE with icons", e);
            return true;
        }
    }

    @Nullable
    private static Bitmap asBitmap(@NonNull Context context, @Nullable Object candidate) {
        if (candidate instanceof Bitmap) {
            return (Bitmap) candidate;
        }
        if (candidate instanceof Icon) {
            Drawable drawable = ((Icon) candidate).loadDrawable(context);
            if (drawable instanceof BitmapDrawable) {
                return ((BitmapDrawable) drawable).getBitmap();
            }
        }
        return null;
    }

    private static boolean isSameBitmap(@NonNull Bitmap first, @NonNull Bitmap second) {
        return first == second || first.sameAs(second);
    }

    @NonNull
    private List<AttachmentInfo> extractFromMessagingStyle(
            @NonNull NotificationCompat.MessagingStyle messagingStyle) {
        List<AttachmentInfo> attachments = new ArrayList<>();
        try {
            List<NotificationCompat.MessagingStyle.Message> messages = messagingStyle.getMessages();
            int currentIndex = NotificationMessageSelector.findCurrentIndex(messages);
            if (currentIndex < 0) {
                return attachments;
            }
            NotificationCompat.MessagingStyle.Message current = messages.get(currentIndex);
            // Si el mensaje actual no trae dataUri no se agrupa con anteriores ni se hereda.
            if (current == null || current.getDataUri() == null) {
                return attachments;
            }

            long currentTimestamp = current.getTimestamp();
            for (NotificationCompat.MessagingStyle.Message message : messages) {
                if (message == null) {
                    continue;
                }
                boolean sameAlbumItem = message == current
                        || (currentTimestamp > 0L
                        && message.getTimestamp() == currentTimestamp
                        && NotificationMessageSelector.isSameSender(message, current));
                if (!sameAlbumItem) {
                    continue;
                }
                Uri dataUri = message.getDataUri();
                if (dataUri != null && isAcceptedUri(dataUri)) {
                    AttachmentInfo info = saveUri(dataUri);
                    if (info != null) {
                        attachments.add(info);
                    }
                }
            }
        } catch (Exception e) {
            Log.d(TAG, "No MessagingStyle or error extracting", e);
        }
        return attachments;
    }

    private boolean isAcceptedUri(@NonNull Uri uri) {
        String scheme = uri.getScheme();
        if (!"content".equals(scheme) && !"file".equals(scheme)) {
            return false;
        }

        ContentResolver resolver = context.getContentResolver();
        String mimeType = null;
        try {
            mimeType = resolver.getType(uri);
        } catch (Exception e) {
            Log.d(TAG, "Could not resolve MIME type for " + uri, e);
        }
        String displayName = resolveDisplayName(resolver, uri);
        if ((mimeType == null || mimeType.trim().isEmpty()) && displayName != null) {
            mimeType = AttachmentPolicy.mimeForExtension(
                    AttachmentPolicy.extensionForFilename(displayName));
        }
        return AttachmentPolicy.isAccepted(mimeType, displayName);
    }

    @Nullable
    private AttachmentInfo saveBitmap(@NonNull Bitmap bitmap, @NonNull String mimeType,
                                      @NonNull AttachmentInfo.SourceType sourceType) {
        long maxBytes = AttachmentPolicy.getMaxBytes(AttachmentPolicy.Kind.IMAGE);
        String id = UUID.randomUUID().toString();
        String extension = AttachmentPolicy.extensionForMime(mimeType);
        File outputFile = new File(attachmentsDir,
                AttachmentPolicy.storedFileName(id, extension));

        try {
            Bitmap.CompressFormat format = getCompressFormat(mimeType);
            try (FileOutputStream fos = new FileOutputStream(outputFile)) {
                if (!bitmap.compress(format, 85, fos)) {
                    throw new IOException("Bitmap.compress returned false for " + format);
                }
            }

            long fileSize = outputFile.length();
            if (fileSize > maxBytes) {
                outputFile.delete();
                Log.w(TAG, "Image too large: " + fileSize);
                return null;
            }

            String thumbnailBase64 = generateThumbnail(bitmap);
            String filename = AttachmentPolicy.filenameForExtension(
                    AttachmentPolicy.storedFileName(id, extension), extension);

            return new AttachmentInfo(id, mimeType, fileSize, sourceType,
                                    outputFile.getAbsolutePath(), thumbnailBase64,
                                    filename, extension,
                                    AttachmentPolicy.Kind.IMAGE.name(), SOURCE_NOTIFICATION);
        } catch (IOException e) {
            Log.e(TAG, "Error saving bitmap", e);
            if (outputFile.exists()) {
                outputFile.delete();
            }
            return null;
        }
    }

    @Nullable
    private AttachmentInfo saveUri(@NonNull Uri uri) {
        ContentResolver resolver = context.getContentResolver();

        try {
            String mimeType = resolver.getType(uri);
            String displayName = resolveDisplayName(resolver, uri);
            if ((mimeType == null || mimeType.trim().isEmpty()) && displayName != null) {
                mimeType = AttachmentPolicy.mimeForExtension(
                        AttachmentPolicy.extensionForFilename(displayName));
            }
            if (!AttachmentPolicy.isAccepted(mimeType, displayName)) {
                Log.d(TAG, "Rejected attachment type: " + mimeType);
                return null;
            }

            String resolvedMime = AttachmentPolicy.resolveMime(mimeType, displayName);
            AttachmentPolicy.Kind kind = AttachmentPolicy.kindForMime(resolvedMime, displayName);
            long maxBytes = AttachmentPolicy.getMaxBytes(kind);
            if (maxBytes <= 0L) {
                return null;
            }

            // Single source of truth: resolve the extension once and build both
            // the reported filename and the on-disk name from it.
            String extension = AttachmentPolicy.extensionForMime(resolvedMime);
            if (AttachmentPolicy.DEFAULT_EXTENSION.equals(extension)) {
                extension = AttachmentPolicy.extensionForFilename(displayName);
            }
            String filename = AttachmentPolicy.filenameForExtension(displayName, extension);

            if (kind == AttachmentPolicy.Kind.IMAGE) {
                return saveImageUri(uri, resolvedMime, filename, extension, maxBytes);
            }

            try (InputStream inputStream = openStream(resolver, uri, resolvedMime)) {
                if (inputStream == null) {
                    return null;
                }
                return saveBinaryStream(inputStream, filename, resolvedMime, maxBytes, attachmentsDir);
            }
        } catch (SecurityException e) {
            Log.w(TAG, "Permission denied reading URI: " + uri, e);
            return null;
        } catch (IOException e) {
            Log.e(TAG, "Error saving URI", e);
            return null;
        }
    }

    @Nullable
    private AttachmentInfo saveImageUri(@NonNull Uri uri, @NonNull String mimeType,
                                        @NonNull String filename, @NonNull String extension,
                                        long maxBytes) {
        String id = UUID.randomUUID().toString();
        File outputFile = new File(attachmentsDir,
                AttachmentPolicy.storedFileName(id, extension));
        ContentResolver resolver = context.getContentResolver();

        try {
            try (InputStream inputStream = openStream(resolver, uri, mimeType);
                 FileOutputStream outputStream = new FileOutputStream(outputFile)) {
                if (inputStream == null) {
                    outputFile.delete();
                    return null;
                }
                copyWithLimit(inputStream, outputStream, maxBytes);
            }
        } catch (FileTooLargeException e) {
            outputFile.delete();
            Log.w(TAG, "Image from URI too large");
            return null;
        } catch (IOException e) {
            outputFile.delete();
            Log.e(TAG, "Error saving image URI", e);
            return null;
        }

        long fileSize = outputFile.length();
        // Two-pass decode: read only the bounds, compute a power-of-two sample
        // size and then decode the scaled bitmap. A huge JPEG never reaches the
        // full-resolution allocation that used to trigger OOM.
        Bitmap bitmap = decodeSampledBitmap(outputFile, THUMBNAIL_DECODE_MAX_SIZE);
        String thumbnailBase64 = bitmap != null ? generateThumbnail(bitmap) : null;
        if (bitmap != null) {
            bitmap.recycle();
        }

        return new AttachmentInfo(id, mimeType, fileSize, AttachmentInfo.SourceType.URI,
                                outputFile.getAbsolutePath(), thumbnailBase64,
                                filename, extension,
                                AttachmentPolicy.Kind.IMAGE.name(), SOURCE_NOTIFICATION);
    }

    /**
     * Decodes an image in two passes: the first one only reads the bounds and the
     * second one applies the computed {@code inSampleSize}. Returns {@code null} when
     * the image cannot be read or there is not enough memory for the thumbnail.
     */
    @Nullable
    @VisibleForTesting
    static Bitmap decodeSampledBitmap(@NonNull File file, int maxDimension) {
        if (maxDimension <= 0) {
            return null;
        }
        String path = file.getAbsolutePath();
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try {
            BitmapFactory.decodeFile(path, bounds);
        } catch (OutOfMemoryError e) {
            Log.e(TAG, "Out of memory reading image bounds", e);
            return null;
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null;
        }

        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = calculateInSampleSize(
                bounds.outWidth, bounds.outHeight, maxDimension, maxDimension);
        try {
            return BitmapFactory.decodeFile(path, options);
        } catch (OutOfMemoryError e) {
            Log.e(TAG, "Out of memory decoding image", e);
            return null;
        }
    }

    /**
     * Largest power of two that keeps the decoded bitmap at or above the requested
     * dimensions without ever exceeding them by more than 2x.
     */
    @VisibleForTesting
    static int calculateInSampleSize(int width, int height, int reqWidth, int reqHeight) {
        if (width <= 0 || height <= 0 || reqWidth <= 0 || reqHeight <= 0) {
            return 1;
        }
        int inSampleSize = 1;
        while ((width / (inSampleSize * 2)) >= reqWidth
                && (height / (inSampleSize * 2)) >= reqHeight) {
            inSampleSize *= 2;
        }
        return inSampleSize;
    }

    /**
     * Copia un stream a un archivo sin decodificarlo ni recomprimirlo. Pensado para
     * documentos y audio; el llamador debe cerrar el stream de entrada.
     *
     * @param in         contenido del adjunto
     * @param filename   nombre visible original (puede venir con ruta)
     * @param mimeType   MIME detectado (se infiere del nombre si es nulo/genérico)
     * @param maxBytes   tope de bytes aceptado
     * @param targetDir  directorio donde crear el archivo
     * @return metadatos del adjunto guardado o {@code null} si se supera el tope o falla la I/O
     */
    @VisibleForTesting
    @Nullable
    static AttachmentInfo saveBinaryStream(@NonNull InputStream in, @Nullable String filename,
                                           @Nullable String mimeType, long maxBytes,
                                           @NonNull File targetDir) {
        if (maxBytes <= 0L) {
            return null;
        }
        if (!targetDir.exists() && !targetDir.mkdirs() && !targetDir.isDirectory()) {
            Log.w(TAG, "Could not create attachments directory");
            return null;
        }

        String id = UUID.randomUUID().toString();
        String resolvedMime = AttachmentPolicy.resolveMime(mimeType, filename);
        String extension = AttachmentPolicy.extensionForMime(resolvedMime);
        if (AttachmentPolicy.DEFAULT_EXTENSION.equals(extension)) {
            extension = AttachmentPolicy.extensionForFilename(filename);
        }
        String storedName = AttachmentPolicy.storedFileName(id, extension);
        String safeFilename = AttachmentPolicy.filenameForExtension(
                filename != null && !filename.trim().isEmpty() ? filename : storedName,
                extension);
        String kind = AttachmentPolicy.kindForMime(resolvedMime, safeFilename).name();
        File outputFile = new File(targetDir, storedName);

        try (FileOutputStream outputStream = new FileOutputStream(outputFile)) {
            copyWithLimit(in, outputStream, maxBytes);
        } catch (FileTooLargeException e) {
            outputFile.delete();
            Log.w(TAG, "Attachment too large: " + resolvedMime);
            return null;
        } catch (IOException e) {
            outputFile.delete();
            Log.e(TAG, "Error saving attachment", e);
            return null;
        }

        return new AttachmentInfo(id, resolvedMime, outputFile.length(),
                AttachmentInfo.SourceType.URI, outputFile.getAbsolutePath(), null,
                safeFilename, extension, kind, SOURCE_NOTIFICATION);
    }

    private static void copyWithLimit(@NonNull InputStream in, @NonNull FileOutputStream out,
                                      long maxBytes) throws IOException {
        byte[] buffer = new byte[BUFFER_SIZE];
        long totalSize = 0L;
        int bytesRead;
        while ((bytesRead = in.read(buffer)) != -1) {
            totalSize += bytesRead;
            if (totalSize > maxBytes) {
                throw new FileTooLargeException();
            }
            out.write(buffer, 0, bytesRead);
        }
    }

    @Nullable
    private static InputStream openStream(@NonNull ContentResolver resolver, @NonNull Uri uri,
                                          @Nullable String mimeType) throws IOException {
        if (isVirtualDocument(resolver, uri)) {
            String typedMime = mimeType != null ? mimeType : "*/*";
            try {
                AssetFileDescriptor descriptor =
                        resolver.openTypedAssetFileDescriptor(uri, typedMime, null);
                if (descriptor != null) {
                    InputStream stream = descriptor.createInputStream();
                    if (stream != null) {
                        return new AssetFileInputStream(descriptor, stream);
                    }
                    descriptor.close();
                }
            } catch (IOException | SecurityException e) {
                Log.d(TAG, "Typed stream failed, falling back to openInputStream", e);
            }
        }
        return resolver.openInputStream(uri);
    }

    private static boolean isVirtualDocument(@NonNull ContentResolver resolver, @NonNull Uri uri) {
        if (!"content".equals(uri.getScheme())) {
            return false;
        }
        try (Cursor cursor = resolver.query(uri,
                new String[]{DocumentsContract.Document.COLUMN_FLAGS}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int flagsIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_FLAGS);
                if (flagsIndex >= 0) {
                    int flags = cursor.getInt(flagsIndex);
                    return (flags & DocumentsContract.Document.FLAG_VIRTUAL_DOCUMENT) != 0;
                }
            }
        } catch (Exception e) {
            Log.d(TAG, "Could not read document flags for " + uri, e);
        }
        return false;
    }

    @Nullable
    private static String queryDisplayName(@NonNull ContentResolver resolver, @NonNull Uri uri) {
        if (!"content".equals(uri.getScheme())) {
            return null;
        }
        try (Cursor cursor = resolver.query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (nameIndex >= 0) {
                    return cursor.getString(nameIndex);
                }
            }
        } catch (Exception e) {
            Log.d(TAG, "Could not read display name for " + uri, e);
        }
        return null;
    }

    @Nullable
    private static String resolveDisplayName(@NonNull ContentResolver resolver, @NonNull Uri uri) {
        String displayName = queryDisplayName(resolver, uri);
        if (displayName != null) {
            return displayName;
        }
        String path = uri.getPath();
        if (path != null) {
            int lastSlash = path.lastIndexOf('/');
            return lastSlash >= 0 ? path.substring(lastSlash + 1) : path;
        }
        return uri.getLastPathSegment();
    }

    @Nullable
    private String generateThumbnail(@NonNull Bitmap original) {
        try {
            int width = original.getWidth();
            int height = original.getHeight();

            if (width <= THUMBNAIL_MAX_SIZE && height <= THUMBNAIL_MAX_SIZE) {
                return bitmapToBase64(original);
            }

            float scale = Math.min((float) THUMBNAIL_MAX_SIZE / width,
                                 (float) THUMBNAIL_MAX_SIZE / height);
            int newWidth = Math.round(width * scale);
            int newHeight = Math.round(height * scale);

            Bitmap thumbnail = Bitmap.createScaledBitmap(original, newWidth, newHeight, true);
            try {
                return bitmapToBase64(thumbnail);
            } finally {
                thumbnail.recycle();
            }
        } catch (OutOfMemoryError e) {
            Log.e(TAG, "Out of memory generating thumbnail", e);
            return null;
        } catch (Exception e) {
            Log.e(TAG, "Error generating thumbnail", e);
            return null;
        }
    }

    @NonNull
    private String bitmapToBase64(@NonNull Bitmap bitmap) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.JPEG, 70, baos);
        byte[] imageBytes = baos.toByteArray();
        return Base64.encodeToString(imageBytes, Base64.NO_WRAP);
    }

    @NonNull
    private String getExtensionFromMimeType(@NonNull String mimeType) {
        return "." + AttachmentPolicy.extensionForMime(mimeType);
    }

    @NonNull
    private Bitmap.CompressFormat getCompressFormat(@NonNull String mimeType) {
        String normalized = AttachmentPolicy.normalizeMime(mimeType);
        if (normalized != null && normalized.contains("png")) {
            return Bitmap.CompressFormat.PNG;
        } else if (normalized != null && normalized.contains("webp")
                && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            return Bitmap.CompressFormat.WEBP_LOSSLESS;
        }
        return Bitmap.CompressFormat.JPEG;
    }

    @Nullable
    public String getAttachmentPath(@Nullable String attachmentId) {
        File file = findAttachmentFile(attachmentId);
        return file != null ? file.getAbsolutePath() : null;
    }

    public boolean deleteAttachment(@Nullable String attachmentId) {
        File file = findAttachmentFile(attachmentId);
        return file != null && file.delete();
    }

    /**
     * Resolves a stored attachment by its full id. Empty or partial ids are
     * rejected explicitly instead of matching the first file that shares the
     * prefix (which used to leak unrelated attachments).
     */
    @Nullable
    private File findAttachmentFile(@Nullable String attachmentId) {
        if (attachmentId == null) {
            return null;
        }
        String id = attachmentId.trim();
        if (id.isEmpty() || !ATTACHMENT_ID_PATTERN.matcher(id).matches()) {
            return null;
        }
        File[] files = attachmentsDir.listFiles();
        if (files == null) {
            return null;
        }
        String prefix = id + ".";
        File match = null;
        for (File file : files) {
            String name = file.getName();
            if (!name.startsWith(prefix)) {
                continue;
            }
            // Stored names are exactly <id>.<extension>; a second dot means the
            // id is only a prefix of another attachment name.
            if (name.indexOf('.', prefix.length()) >= 0) {
                continue;
            }
            if (match != null) {
                Log.w(TAG, "Ambiguous attachment id: " + id);
                return null;
            }
            match = file;
        }
        return match;
    }

    private static final class FileTooLargeException extends IOException {
    }

    /**
     * Cierra también el descriptor del documento virtual subyacente.
     */
    private static final class AssetFileInputStream extends FilterInputStream {
        private final AssetFileDescriptor descriptor;

        AssetFileInputStream(@NonNull AssetFileDescriptor descriptor, @NonNull InputStream in) {
            super(in);
            this.descriptor = descriptor;
        }

        @Override
        public void close() throws IOException {
            try {
                super.close();
            } finally {
                descriptor.close();
            }
        }
    }
}
