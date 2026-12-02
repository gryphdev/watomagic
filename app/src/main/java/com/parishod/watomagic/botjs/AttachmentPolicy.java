package com.parishod.watomagic.botjs;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.parishod.watomagic.model.preferences.PreferencesManager;

import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Central policy for attachment types: allowed MIME types, per-kind size limits,
 * extension mapping, filename sanitizing and the Base64 transport limit.
 *
 * <p>{@link Kind#VIDEO} and {@link Kind#OTHER} are kept only as classification
 * markers: they are never accepted and cannot be configured.</p>
 */
public final class AttachmentPolicy {

    public enum Kind {
        IMAGE,
        DOCUMENT,
        AUDIO,
        /** Legacy marker: rejected by {@link #isAccepted}. */
        VIDEO,
        /** Legacy marker for unknown types: rejected by {@link #isAccepted}. */
        OTHER
    }

    public static final long MB = 1024L * 1024L;
    public static final long HARD_MAX_BYTES = 100L * MB;
    public static final long MIN_ENABLED_BYTES = 1L * MB;
    public static final long IMAGE_MAX_BYTES = 5L * MB;
    public static final long DOCUMENT_MAX_BYTES = 100L * MB;
    public static final long AUDIO_MAX_BYTES = 16L * MB;
    public static final long VIDEO_MAX_BYTES = 16L * MB;
    public static final long OTHER_MAX_BYTES = 20L * MB;
    public static final long BASE64_MIN_BYTES = 1L * MB;
    public static final long BASE64_MAX_BYTES = 20L * MB;
    public static final String MIME_OCTET_STREAM = "application/octet-stream";
    public static final String DEFAULT_EXTENSION = "bin";

    private static final String SOURCE_MIME_SEPARATOR = ";";
    private static final int MAX_FILENAME_LENGTH = 120;
    private static final int MAX_EXTENSION_LENGTH = 10;

    private static final Map<String, Kind> MIME_KINDS;
    private static final Map<String, String> MIME_EXTENSIONS;
    private static final Map<String, String> EXTENSION_MIMES;
    private static final AtomicLong[] MAX_BYTES;

    private static volatile long maxBase64Bytes = 8L * MB;

    static {
        Map<String, Kind> mimeKinds = new HashMap<>();
        Map<String, String> mimeExtensions = new HashMap<>();
        Map<String, String> extensionMimes = new HashMap<>();

        addType(mimeKinds, mimeExtensions, extensionMimes, Kind.IMAGE, "image/jpeg", "jpg");
        registerAlias(mimeKinds, mimeExtensions, Kind.IMAGE, "image/jpg", "jpg");
        addType(mimeKinds, mimeExtensions, extensionMimes, Kind.IMAGE, "image/png", "png");
        addType(mimeKinds, mimeExtensions, extensionMimes, Kind.IMAGE, "image/webp", "webp");
        addType(mimeKinds, mimeExtensions, extensionMimes, Kind.IMAGE, "image/gif", "gif");

        addType(mimeKinds, mimeExtensions, extensionMimes, Kind.DOCUMENT, "application/pdf", "pdf");
        addType(mimeKinds, mimeExtensions, extensionMimes, Kind.DOCUMENT, "text/plain", "txt");

        addType(mimeKinds, mimeExtensions, extensionMimes, Kind.AUDIO, "audio/aac", "aac");
        addType(mimeKinds, mimeExtensions, extensionMimes, Kind.AUDIO, "audio/amr", "amr");
        addType(mimeKinds, mimeExtensions, extensionMimes, Kind.AUDIO, "audio/mpeg", "mp3");
        addType(mimeKinds, mimeExtensions, extensionMimes, Kind.AUDIO, "audio/mp4", "m4a");
        addType(mimeKinds, mimeExtensions, extensionMimes, Kind.AUDIO, "audio/ogg", "ogg");
        addType(mimeKinds, mimeExtensions, extensionMimes, Kind.AUDIO, "audio/opus", "opus");
        addType(mimeKinds, mimeExtensions, extensionMimes, Kind.AUDIO, "audio/x-m4a", "m4a");

        addType(mimeKinds, mimeExtensions, extensionMimes, Kind.VIDEO, "video/mp4", "mp4");
        addType(mimeKinds, mimeExtensions, extensionMimes, Kind.VIDEO, "video/3gpp", "3gp");

        // Common aliases for extensions that share the same canonical MIME type.
        extensionMimes.put("jpeg", "image/jpeg");

        MIME_KINDS = Collections.unmodifiableMap(mimeKinds);
        MIME_EXTENSIONS = Collections.unmodifiableMap(mimeExtensions);
        EXTENSION_MIMES = Collections.unmodifiableMap(extensionMimes);

        MAX_BYTES = new AtomicLong[Kind.values().length];
        for (Kind kind : Kind.values()) {
            MAX_BYTES[kind.ordinal()] = new AtomicLong(0L);
        }
        resetToDefaults();
    }

    private AttachmentPolicy() {
    }

    /**
     * Resets every per-kind limit to its default value.
     */
    public static void resetToDefaults() {
        MAX_BYTES[Kind.IMAGE.ordinal()].set(5L * MB);
        MAX_BYTES[Kind.DOCUMENT.ordinal()].set(20L * MB);
        MAX_BYTES[Kind.AUDIO.ordinal()].set(16L * MB);
        // Video is a hook only: the size is defined but extraction is disabled.
        MAX_BYTES[Kind.VIDEO.ordinal()].set(16L * MB);
        MAX_BYTES[Kind.OTHER.ordinal()].set(0L);
        maxBase64Bytes = 8L * MB;
    }

    /**
     * Applies the user-configured limits from {@code PreferencesManager} to the policy.
     * Values that were never configured keep the policy defaults. Clamping and minimums
     * are handled by {@link #setMaxBytes(Kind, long)} and {@link #setMaxBase64Bytes(long)}.
     */
    public static void applyAttachmentLimits(@NonNull Context context) {
        PreferencesManager preferences = PreferencesManager.getPreferencesInstance(context);
        applyIfConfigured(Kind.IMAGE, preferences.getBotJsImageLimitBytes());
        applyIfConfigured(Kind.DOCUMENT, preferences.getBotJsDocumentLimitBytes());
        applyIfConfigured(Kind.AUDIO, preferences.getBotJsAudioLimitBytes());

        long base64 = preferences.getBotJsBase64LimitBytes();
        if (base64 >= 0L) {
            setMaxBase64Bytes(base64);
        }
    }

    private static void applyIfConfigured(@NonNull Kind kind, long bytes) {
        if (bytes >= 0L) {
            setMaxBytes(kind, bytes);
        }
    }

    public static void setMaxBytes(@NonNull Kind kind, long bytes) {
        long clamped = Math.max(0L, Math.min(bytes, HARD_MAX_BYTES));
        if (kind == Kind.IMAGE || kind == Kind.DOCUMENT || kind == Kind.AUDIO) {
            clamped = Math.max(MIN_ENABLED_BYTES, clamped);
        }
        MAX_BYTES[kind.ordinal()].set(clamped);
    }

    public static long getMaxBytes(@NonNull Kind kind) {
        return MAX_BYTES[kind.ordinal()].get();
    }

    public static long getMaxBase64Bytes() {
        return maxBase64Bytes;
    }

    public static void setMaxBase64Bytes(long bytes) {
        maxBase64Bytes = Math.max(0L, Math.min(bytes, HARD_MAX_BYTES));
    }

    /**
     * Clamps a user-configured value to the configurable range of the given kind.
     * Only image, document and audio have a user-facing limit today.
     */
    public static long clampLimitBytes(@NonNull Kind kind, long bytes) {
        long max;
        long min;
        switch (kind) {
            case IMAGE:
                min = MIN_ENABLED_BYTES;
                max = IMAGE_MAX_BYTES;
                break;
            case DOCUMENT:
                min = MIN_ENABLED_BYTES;
                max = DOCUMENT_MAX_BYTES;
                break;
            case AUDIO:
                min = MIN_ENABLED_BYTES;
                max = AUDIO_MAX_BYTES;
                break;
            case VIDEO:
                min = 0L;
                max = VIDEO_MAX_BYTES;
                break;
            case OTHER:
            default:
                min = 0L;
                max = OTHER_MAX_BYTES;
                break;
        }
        return Math.max(min, Math.min(bytes, max));
    }

    /**
     * Clamps the Base64 transport limit to its configurable range.
     */
    public static long clampBase64LimitBytes(long bytes) {
        return Math.max(BASE64_MIN_BYTES, Math.min(bytes, BASE64_MAX_BYTES));
    }

    /**
     * Rounds a byte value to the nearest whole megabyte for display.
     */
    public static int toMegabytes(long bytes) {
        return (int) Math.max(0L, Math.round(bytes / (double) MB));
    }

    /**
     * Classifies a MIME type. When the MIME type is missing (or generic) the filename
     * extension is used as fallback.
     */
    @NonNull
    public static Kind kindForMime(@Nullable String mime) {
        return kindForMime(mime, null);
    }

    @NonNull
    public static Kind kindForMime(@Nullable String mime, @Nullable String filename) {
        String resolved = resolveMime(mime, filename);
        Kind kind = MIME_KINDS.get(resolved);
        return kind != null ? kind : Kind.OTHER;
    }

    /**
     * Returns true when the MIME type is accepted by the current policy.
     * Only images, documents and audio are accepted; video and unknown types
     * are always rejected (there is no opt-in anymore).
     */
    public static boolean isAccepted(@Nullable String mime, @Nullable String filename) {
        Kind kind = kindForMime(mime, filename);
        switch (kind) {
            case IMAGE:
            case DOCUMENT:
            case AUDIO:
                return getMaxBytes(kind) > 0L;
            case VIDEO:
            case OTHER:
            default:
                return false;
        }
    }

    /**
     * Normalizes a MIME type: trims it, lowercases it and drops any parameters.
     */
    @Nullable
    public static String normalizeMime(@Nullable String mime) {
        if (mime == null) {
            return null;
        }
        String normalized = mime.trim().toLowerCase(Locale.US);
        int separator = normalized.indexOf(SOURCE_MIME_SEPARATOR);
        if (separator >= 0) {
            normalized = normalized.substring(0, separator).trim();
        }
        return normalized.isEmpty() ? null : normalized;
    }

    /**
     * Resolves the effective MIME type, inferring it from the filename when the
     * provided value is missing <em>or unknown</em>. This covers providers that
     * report plausible-but-unmapped types such as {@code application/x-pdf}
     * for an actual {@code .pdf} file.
     */
    @NonNull
    public static String resolveMime(@Nullable String mime, @Nullable String filename) {
        String normalized = normalizeMime(mime);
        if (normalized != null && MIME_KINDS.containsKey(normalized)) {
            return normalized;
        }
        String extension = extensionForFilename(filename);
        String inferred = EXTENSION_MIMES.get(extension);
        if (inferred != null) {
            return inferred;
        }
        return normalized != null ? normalized : MIME_OCTET_STREAM;
    }

    /**
     * Returns the canonical extension (without the leading dot) for a MIME type.
     */
    @NonNull
    public static String extensionForMime(@Nullable String mime) {
        String normalized = normalizeMime(mime);
        if (normalized != null) {
            String extension = MIME_EXTENSIONS.get(normalized);
            if (extension != null) {
                return extension;
            }
        }
        return DEFAULT_EXTENSION;
    }

    /**
     * Returns the canonical MIME type for an extension (with or without leading dot).
     */
    @NonNull
    public static String mimeForExtension(@Nullable String extension) {
        String normalized = normalizeExtension(extension);
        String mime = EXTENSION_MIMES.get(normalized);
        return mime != null ? mime : MIME_OCTET_STREAM;
    }

    /**
     * Extracts a safe extension from a filename, falling back to "bin".
     */
    @NonNull
    public static String extensionForFilename(@Nullable String filename) {
        if (filename == null) {
            return DEFAULT_EXTENSION;
        }
        int dot = filename.lastIndexOf('.');
        if (dot < 0 || dot == filename.length() - 1) {
            return DEFAULT_EXTENSION;
        }
        String extension = normalizeExtension(filename.substring(dot + 1));
        return extension.isEmpty() ? DEFAULT_EXTENSION : extension;
    }

    /**
     * Sanitizes a display name: removes paths, control characters and characters that
     * are invalid on common filesystems, truncates it and guarantees an extension.
     */
    @NonNull
    public static String sanitizeFilename(@Nullable String name, @Nullable String fallbackExtension) {
        String fallback = normalizeExtension(fallbackExtension);
        if (fallback.isEmpty()) {
            fallback = DEFAULT_EXTENSION;
        }

        String candidate = name != null ? name : "";
        int lastSlash = Math.max(candidate.lastIndexOf('/'), candidate.lastIndexOf('\\'));
        if (lastSlash >= 0) {
            candidate = candidate.substring(lastSlash + 1);
        }

        StringBuilder builder = new StringBuilder(candidate.length());
        for (int i = 0; i < candidate.length(); i++) {
            char c = candidate.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                continue;
            }
            if (c == '/' || c == '\\' || c == ':' || c == '*' || c == '?'
                    || c == '"' || c == '<' || c == '>' || c == '|') {
                continue;
            }
            builder.append(c);
        }

        String cleaned = trimDotsAndSpaces(builder.toString());
        if (cleaned.isEmpty()) {
            cleaned = "attachment";
        }

        int dot = cleaned.lastIndexOf('.');
        String baseName;
        String extension;
        if (dot > 0 && dot < cleaned.length() - 1) {
            baseName = cleaned.substring(0, dot);
            extension = cleaned.substring(dot + 1);
            if (extension.length() > MAX_EXTENSION_LENGTH) {
                baseName = cleaned;
                extension = fallback;
            }
        } else {
            baseName = cleaned;
            extension = fallback;
        }

        baseName = trimDotsAndSpaces(baseName);
        if (baseName.isEmpty()) {
            baseName = "attachment";
        }

        int maxBaseLength = MAX_FILENAME_LENGTH - extension.length() - 1;
        if (maxBaseLength < 1) {
            extension = fallback;
            maxBaseLength = Math.max(1, MAX_FILENAME_LENGTH - extension.length() - 1);
        }
        if (baseName.length() > maxBaseLength) {
            baseName = trimDotsAndSpaces(baseName.substring(0, maxBaseLength));
        }
        if (baseName.isEmpty()) {
            baseName = "attachment";
        }

        return baseName + "." + extension;
    }

    /**
     * Single source of truth for the attachment name/extension pair. The returned
     * display name always ends with the canonical {@code extension}, so
     * {@link com.parishod.watomagic.replyproviders.model.AttachmentInfo#getFilename()},
     * its extension and the suffix of the file on disk can never diverge.
     */
    @NonNull
    public static String filenameForExtension(@Nullable String displayName,
                                              @Nullable String extension) {
        String canonical = normalizeExtension(extension);
        if (canonical.isEmpty()) {
            canonical = DEFAULT_EXTENSION;
        }
        String safe = sanitizeFilename(displayName, canonical);
        int dot = safe.lastIndexOf('.');
        String base = dot > 0 ? safe.substring(0, dot) : safe;
        return base + "." + canonical;
    }

    /**
     * Name of the file actually written to the attachments directory. Kept here so
     * every extractor path builds it the same way as the reported extension.
     */
    @NonNull
    public static String storedFileName(@NonNull String id, @Nullable String extension) {
        String canonical = normalizeExtension(extension);
        if (canonical.isEmpty()) {
            canonical = DEFAULT_EXTENSION;
        }
        return id + "." + canonical;
    }

    @NonNull
    private static String normalizeExtension(@Nullable String extension) {
        if (extension == null) {
            return "";
        }
        String normalized = extension.trim().toLowerCase(Locale.US);
        while (normalized.startsWith(".")) {
            normalized = normalized.substring(1);
        }
        StringBuilder builder = new StringBuilder(normalized.length());
        for (int i = 0; i < normalized.length(); i++) {
            char c = normalized.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                builder.append(c);
            }
        }
        String result = builder.toString();
        if (result.length() > MAX_EXTENSION_LENGTH) {
            result = result.substring(0, MAX_EXTENSION_LENGTH);
        }
        return result;
    }

    @NonNull
    private static String trimDotsAndSpaces(@NonNull String value) {
        int start = 0;
        int end = value.length();
        while (start < end && (value.charAt(start) == ' ' || value.charAt(start) == '.')) {
            start++;
        }
        while (end > start && (value.charAt(end - 1) == ' ' || value.charAt(end - 1) == '.')) {
            end--;
        }
        return value.substring(start, end);
    }

    private static void addType(@NonNull Map<String, Kind> mimeKinds,
                                @NonNull Map<String, String> mimeExtensions,
                                @NonNull Map<String, String> extensionMimes,
                                @NonNull Kind kind,
                                @NonNull String mime,
                                @NonNull String extension) {
        mimeKinds.put(mime, kind);
        mimeExtensions.put(mime, extension);
        if (!extensionMimes.containsKey(extension)) {
            extensionMimes.put(extension, mime);
        }
    }

    private static void registerAlias(@NonNull Map<String, Kind> mimeKinds,
                                      @NonNull Map<String, String> mimeExtensions,
                                      @NonNull Kind kind,
                                      @NonNull String mime,
                                      @NonNull String extension) {
        mimeKinds.put(mime, kind);
        mimeExtensions.put(mime, extension);
    }
}
