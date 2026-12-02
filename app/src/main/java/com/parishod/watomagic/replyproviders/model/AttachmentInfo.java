package com.parishod.watomagic.replyproviders.model;

import androidx.annotation.Nullable;

/**
 * Información sobre un archivo adjunto extraído de una notificación.
 */
public class AttachmentInfo {
    public enum SourceType {
        BITMAP,  // Extraído desde Notification.EXTRA_PICTURE o largeIcon
        URI,     // Extraído desde MessagingStyle.Message.getDataUri()
        FILE     // Archivo temporal creado por el bot
    }

    private final String id;
    private final String mimeType;
    private final long size;
    private final SourceType sourceType;
    @Nullable
    private final String temporaryPath;
    @Nullable
    private final String thumbnailBase64;

    @Nullable
    private String filename;
    @Nullable
    private String extension;
    @Nullable
    private String kind;
    @Nullable
    private String source;

    public AttachmentInfo(String id, String mimeType, long size, SourceType sourceType,
                          @Nullable String temporaryPath, @Nullable String thumbnailBase64) {
        this(id, mimeType, size, sourceType, temporaryPath, thumbnailBase64, null, null, null, null);
    }

    public AttachmentInfo(String id, String mimeType, long size, SourceType sourceType,
                          @Nullable String temporaryPath, @Nullable String thumbnailBase64,
                          @Nullable String filename, @Nullable String extension,
                          @Nullable String kind, @Nullable String source) {
        this.id = id;
        this.mimeType = mimeType;
        this.size = size;
        this.sourceType = sourceType;
        this.temporaryPath = temporaryPath;
        this.thumbnailBase64 = thumbnailBase64;
        this.filename = filename;
        this.extension = extension;
        this.kind = kind;
        this.source = source;
    }

    public String getId() {
        return id;
    }

    public String getMimeType() {
        return mimeType;
    }

    public long getSize() {
        return size;
    }

    public SourceType getSourceType() {
        return sourceType;
    }

    @Nullable
    public String getTemporaryPath() {
        return temporaryPath;
    }

    @Nullable
    public String getThumbnailBase64() {
        return thumbnailBase64;
    }

    @Nullable
    public String getFilename() {
        return filename;
    }

    public void setFilename(@Nullable String filename) {
        this.filename = filename;
    }

    @Nullable
    public String getExtension() {
        return extension;
    }

    public void setExtension(@Nullable String extension) {
        this.extension = extension;
    }

    /**
     * Tipo lógico del adjunto ("IMAGE", "DOCUMENT" o "AUDIO").
     */
    @Nullable
    public String getKind() {
        return kind;
    }

    public void setKind(@Nullable String kind) {
        this.kind = kind;
    }

    /**
     * Origen del adjunto ("notification").
     */
    @Nullable
    public String getSource() {
        return source;
    }

    public void setSource(@Nullable String source) {
        this.source = source;
    }

    public boolean hasFile() {
        return temporaryPath != null;
    }
}
