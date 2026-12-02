package com.parishod.watomagic.botjs;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Detecta placeholders de media de WhatsApp (ej. "📷 Foto", "📄 Documento")
 * sin confundirlos con mensajes de texto que contengan el emoji en otra posición.
 */
public final class MediaPlaceholderDetector {

    public static final String KIND_IMAGE = "image";
    public static final String KIND_DOCUMENT = "document";
    public static final String KIND_AUDIO = "audio";
    public static final String KIND_VIDEO = "video";
    public static final String KIND_STICKER = "sticker";

    private static final String CAMERA_EMOJI = "\uD83D\uDCF7";        // 📷
    private static final String DOCUMENT_EMOJI = "\uD83D\uDCC4";      // 📄
    private static final String PAPERCLIP_EMOJI = "\uD83D\uDCCE";     // 📎
    private static final String MUSIC_EMOJI = "\uD83C\uDFB5";         // 🎵
    private static final String MIC_EMOJI = "\uD83C\uDFA4";           // 🎤
    private static final String HEADPHONES_EMOJI = "\uD83C\uDFA7";    // 🎧
    private static final String MOVIE_EMOJI = "\uD83C\uDFA5";         // 🎥
    private static final String VIDEO_CAMERA_EMOJI = "\uD83D\uDCF9";  // 📹
    private static final String PALETTE_EMOJI = "\uD83C\uDFA8";       // 🎨

    private static final String OPTIONAL_VARIATION_SELECTOR = "\uFE0F?";

    private static final Set<String> WHATSAPP_PACKAGES = new HashSet<>(Arrays.asList(
            "com.whatsapp",
            "com.whatsapp.w4b"
    ));

    private MediaPlaceholderDetector() {
    }

    /**
     * Tipos de placeholder soportados, en orden de evaluación (el sticker va primero
     * porque comparte el emoji de cámara con las fotos).
     */
    private enum MediaKind {
        STICKER(KIND_STICKER,
                placeholderPattern(emojis(CAMERA_EMOJI, PALETTE_EMOJI), "Stickers?", true)),
        IMAGE(KIND_IMAGE,
                placeholderPattern(emojis(CAMERA_EMOJI),
                        "Fotos?|Photos?|Images?|Im[aá]genes?|Imagenes|GIF")),
        DOCUMENT(KIND_DOCUMENT,
                placeholderPattern(emojis(DOCUMENT_EMOJI, PAPERCLIP_EMOJI),
                        "Documentos?|Documents?|PDF|Archivos?|Files?")),
        AUDIO(KIND_AUDIO,
                placeholderPattern(emojis(MUSIC_EMOJI, MIC_EMOJI, HEADPHONES_EMOJI),
                        "Audio|[Aá]udio|Notas? de voz|Voice messages?|Voice notes?")),
        VIDEO(KIND_VIDEO,
                placeholderPattern(emojis(MOVIE_EMOJI, VIDEO_CAMERA_EMOJI),
                        "Videos?|V[ií]deos?"));

        private final String value;
        private final Pattern pattern;

        MediaKind(String value, Pattern pattern) {
            this.value = value;
            this.pattern = pattern;
        }
    }

    public static boolean isMediaPlaceholder(@NonNull String appPackage,
                                             @Nullable String body,
                                             boolean hasAttachments) {
        if (hasAttachments) {
            return false;
        }
        return detectMediaKind(appPackage, body) != null;
    }

    /**
     * Devuelve el tipo de placeholder de media ("image", "document", "audio", "video",
     * "sticker") o {@code null} si el cuerpo no es un placeholder de WhatsApp.
     */
    @Nullable
    public static String detectMediaKind(@NonNull String appPackage, @Nullable String body) {
        if (body == null || body.isEmpty()) {
            return null;
        }
        if (!WHATSAPP_PACKAGES.contains(appPackage)) {
            return null;
        }
        String text = extractMediaText(body);
        for (MediaKind kind : MediaKind.values()) {
            if (kind.pattern.matcher(text).matches()) {
                return kind.value;
            }
        }
        return null;
    }

    @VisibleForTesting
    @NonNull
    static String extractMediaText(@NonNull String body) {
        int lastColon = body.lastIndexOf(": ");
        if (lastColon >= 0) {
            return body.substring(lastColon + 2).trim();
        }
        return body.trim();
    }

    private static String emojis(String... emoji) {
        StringBuilder builder = new StringBuilder("(?:");
        for (int i = 0; i < emoji.length; i++) {
            if (i > 0) {
                builder.append('|');
            }
            builder.append(emoji[i]).append(OPTIONAL_VARIATION_SELECTOR);
        }
        return builder.append(')').toString();
    }

    private static Pattern placeholderPattern(String emojiAlternatives, String labelAlternatives) {
        return placeholderPattern(emojiAlternatives, labelAlternatives, false);
    }

    /**
     * @param labelRequired si es {@code true} el texto junto al emoji es obligatorio
     *                      (los stickers nunca se detectan solo por el emoji).
     */
    private static Pattern placeholderPattern(String emojiAlternatives,
                                              String labelAlternatives,
                                              boolean labelRequired) {
        String labelGroup = labelRequired
                ? "(?:" + labelAlternatives + ")"
                : "(?:" + labelAlternatives + ")?";
        return Pattern.compile(
                "^\\s*" + emojiAlternatives + "\\s*" + labelGroup + "\\s*$",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
        );
    }
}
