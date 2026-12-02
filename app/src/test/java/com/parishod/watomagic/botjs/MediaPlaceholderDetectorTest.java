package com.parishod.watomagic.botjs;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class MediaPlaceholderDetectorTest {

    @Test
    public void isMediaPlaceholder_directPhoto() {
        assertTrue(MediaPlaceholderDetector.isMediaPlaceholder(
                "com.whatsapp", "📷 Foto", false));
    }

    @Test
    public void isMediaPlaceholder_groupMessage() {
        assertTrue(MediaPlaceholderDetector.isMediaPlaceholder(
                "com.whatsapp", "Juan: 📷 Foto", false));
    }

    @Test
    public void isMediaPlaceholder_emojiOnly() {
        assertTrue(MediaPlaceholderDetector.isMediaPlaceholder(
                "com.whatsapp", "📷", false));
    }

    @Test
    public void isMediaPlaceholder_rejectsMidSentenceEmoji() {
        assertFalse(MediaPlaceholderDetector.isMediaPlaceholder(
                "com.whatsapp", "Me encanta 📷", false));
    }

    @Test
    public void isMediaPlaceholder_rejectsWhenAttachmentsPresent() {
        assertFalse(MediaPlaceholderDetector.isMediaPlaceholder(
                "com.whatsapp", "📷 Foto", true));
    }

    @Test
    public void isMediaPlaceholder_rejectsNonWhatsApp() {
        assertFalse(MediaPlaceholderDetector.isMediaPlaceholder(
                "com.telegram.messenger", "📷 Foto", false));
    }

    @Test
    public void isMediaPlaceholder_document() {
        assertTrue(MediaPlaceholderDetector.isMediaPlaceholder(
                "com.whatsapp", "📄 Documento", false));
    }

    @Test
    public void isMediaPlaceholder_documentInGroupMessage() {
        assertTrue(MediaPlaceholderDetector.isMediaPlaceholder(
                "com.whatsapp.w4b", "Equipo: Ana: 📄 Documento", false));
    }

    @Test
    public void isMediaPlaceholder_paperclipPdf() {
        assertTrue(MediaPlaceholderDetector.isMediaPlaceholder(
                "com.whatsapp", "📎 PDF", false));
    }

    @Test
    public void isMediaPlaceholder_audioVoiceNote() {
        assertTrue(MediaPlaceholderDetector.isMediaPlaceholder(
                "com.whatsapp", "🎤 Nota de voz", false));
    }

    @Test
    public void isMediaPlaceholder_audioVoiceMessage() {
        assertTrue(MediaPlaceholderDetector.isMediaPlaceholder(
                "com.whatsapp", "🎧 Voice message", false));
    }

    @Test
    public void isMediaPlaceholder_audioMusic() {
        assertTrue(MediaPlaceholderDetector.isMediaPlaceholder(
                "com.whatsapp", "🎵 Audio", false));
    }

    @Test
    public void isMediaPlaceholder_video() {
        assertTrue(MediaPlaceholderDetector.isMediaPlaceholder(
                "com.whatsapp", "🎥 Video", false));
    }

    @Test
    public void isMediaPlaceholder_videoCamera() {
        assertTrue(MediaPlaceholderDetector.isMediaPlaceholder(
                "com.whatsapp", "📹 Vídeo", false));
    }

    @Test
    public void isMediaPlaceholder_sticker() {
        assertTrue(MediaPlaceholderDetector.isMediaPlaceholder(
                "com.whatsapp", "📷 Sticker", false));
    }

    @Test
    public void isMediaPlaceholder_paletteSticker() {
        assertTrue(MediaPlaceholderDetector.isMediaPlaceholder(
                "com.whatsapp", "🎨 Sticker", false));
    }

    @Test
    public void isMediaPlaceholder_imagesAccent() {
        assertTrue(MediaPlaceholderDetector.isMediaPlaceholder(
                "com.whatsapp", "📷 Imágenes", false));
    }

    @Test
    public void isMediaPlaceholder_rejectsDocumentWhenAttachmentsPresent() {
        assertFalse(MediaPlaceholderDetector.isMediaPlaceholder(
                "com.whatsapp", "📄 Documento", true));
    }

    @Test
    public void isMediaPlaceholder_rejectsAudioNonWhatsApp() {
        assertFalse(MediaPlaceholderDetector.isMediaPlaceholder(
                "com.telegram.messenger", "🎤 Nota de voz", false));
    }

    @Test
    public void detectMediaKind_defaultsToImageForBareCameraEmoji() {
        assertEquals("image", MediaPlaceholderDetector.detectMediaKind(
                "com.whatsapp", "📷"));
    }

    @Test
    public void detectMediaKind_image() {
        assertEquals("image", MediaPlaceholderDetector.detectMediaKind(
                "com.whatsapp", "📷 Foto"));
    }

    @Test
    public void detectMediaKind_documentWithGroupPrefix() {
        assertEquals("document", MediaPlaceholderDetector.detectMediaKind(
                "com.whatsapp", "Soporte: 📄 Documento"));
    }

    @Test
    public void detectMediaKind_documentWithPaperclip() {
        assertEquals("document", MediaPlaceholderDetector.detectMediaKind(
                "com.whatsapp", "📎 Archivo"));
    }

    @Test
    public void detectMediaKind_audio() {
        assertEquals("audio", MediaPlaceholderDetector.detectMediaKind(
                "com.whatsapp", "🎤 Nota de voz"));
    }

    @Test
    public void detectMediaKind_audioHeadphones() {
        assertEquals("audio", MediaPlaceholderDetector.detectMediaKind(
                "com.whatsapp", "🎧 Voice note"));
    }

    @Test
    public void detectMediaKind_video() {
        assertEquals("video", MediaPlaceholderDetector.detectMediaKind(
                "com.whatsapp", "📹 Video"));
    }

    @Test
    public void detectMediaKind_sticker() {
        assertEquals("sticker", MediaPlaceholderDetector.detectMediaKind(
                "com.whatsapp", "🎨 Sticker"));
    }

    @Test
    public void detectMediaKind_returnsNullForBarePaletteEmoji() {
        assertNull(MediaPlaceholderDetector.detectMediaKind(
                "com.whatsapp", "🎨"));
    }

    @Test
    public void detectMediaKind_returnsNullForNormalText() {
        assertNull(MediaPlaceholderDetector.detectMediaKind(
                "com.whatsapp", "Hola, ¿cómo estás?"));
    }

    @Test
    public void detectMediaKind_returnsNullForMidSentenceEmoji() {
        assertNull(MediaPlaceholderDetector.detectMediaKind(
                "com.whatsapp", "Mira esta 📷 Foto"));
    }

    @Test
    public void detectMediaKind_returnsNullForNonWhatsApp() {
        assertNull(MediaPlaceholderDetector.detectMediaKind(
                "com.telegram.messenger", "📄 Documento"));
    }

    @Test
    public void detectMediaKind_returnsNullForNullBody() {
        assertNull(MediaPlaceholderDetector.detectMediaKind(
                "com.whatsapp", null));
    }

    @Test
    public void extractMediaText_groupUsesSuffix() {
        assertEquals("📷 Foto",
                MediaPlaceholderDetector.extractMediaText("Grupo: Juan: 📷 Foto"));
    }

    @Test
    public void extractMediaText_groupDocumentUsesSuffix() {
        assertEquals("📄 Documento",
                MediaPlaceholderDetector.extractMediaText("Soporte: 📄 Documento"));
    }
}
