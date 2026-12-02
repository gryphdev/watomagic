package com.parishod.watomagic.botjs;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * Pruebas de la política de adjuntos: clasificación MIME, extensiones,
 * saneado de nombres y límites configurables.
 */
public class AttachmentPolicyTest {

    @Before
    public void setUp() {
        AttachmentPolicy.resetToDefaults();
    }

    @After
    public void tearDown() {
        AttachmentPolicy.resetToDefaults();
    }

    @Test
    public void kindForMime_classifiesImages() {
        assertEquals(AttachmentPolicy.Kind.IMAGE, AttachmentPolicy.kindForMime("image/jpeg"));
        assertEquals(AttachmentPolicy.Kind.IMAGE, AttachmentPolicy.kindForMime("image/png"));
        assertEquals(AttachmentPolicy.Kind.IMAGE, AttachmentPolicy.kindForMime("image/webp"));
        assertEquals(AttachmentPolicy.Kind.IMAGE, AttachmentPolicy.kindForMime("image/gif"));
    }

    @Test
    public void kindForMime_classifiesDocuments() {
        assertEquals(AttachmentPolicy.Kind.DOCUMENT, AttachmentPolicy.kindForMime("application/pdf"));
        assertEquals(AttachmentPolicy.Kind.DOCUMENT, AttachmentPolicy.kindForMime("text/plain"));
        assertEquals(AttachmentPolicy.Kind.DOCUMENT,
                AttachmentPolicy.kindForMime("text/plain; charset=utf-8"));
    }

    @Test
    public void kindForMime_classifiesAudio() {
        assertEquals(AttachmentPolicy.Kind.AUDIO, AttachmentPolicy.kindForMime("audio/aac"));
        assertEquals(AttachmentPolicy.Kind.AUDIO, AttachmentPolicy.kindForMime("audio/amr"));
        assertEquals(AttachmentPolicy.Kind.AUDIO, AttachmentPolicy.kindForMime("audio/mpeg"));
        assertEquals(AttachmentPolicy.Kind.AUDIO, AttachmentPolicy.kindForMime("audio/mp4"));
        assertEquals(AttachmentPolicy.Kind.AUDIO, AttachmentPolicy.kindForMime("audio/ogg"));
        assertEquals(AttachmentPolicy.Kind.AUDIO, AttachmentPolicy.kindForMime("audio/opus"));
        assertEquals(AttachmentPolicy.Kind.AUDIO, AttachmentPolicy.kindForMime("audio/x-m4a"));
    }

    @Test
    public void kindForMime_classifiesVideoAsHook() {
        assertEquals(AttachmentPolicy.Kind.VIDEO, AttachmentPolicy.kindForMime("video/mp4"));
        assertEquals(AttachmentPolicy.Kind.VIDEO, AttachmentPolicy.kindForMime("video/3gpp"));
    }

    @Test
    public void kindForMime_unknownMimeIsOther() {
        assertEquals(AttachmentPolicy.Kind.OTHER, AttachmentPolicy.kindForMime("application/zip"));
        assertEquals(AttachmentPolicy.Kind.OTHER, AttachmentPolicy.kindForMime(null));
        assertEquals(AttachmentPolicy.Kind.OTHER, AttachmentPolicy.kindForMime(""));
    }

    @Test
    public void kindForMime_nullMimeFallsBackToExtension() {
        assertEquals(AttachmentPolicy.Kind.DOCUMENT, AttachmentPolicy.kindForMime(null, "informe.PDF"));
        assertEquals(AttachmentPolicy.Kind.DOCUMENT, AttachmentPolicy.kindForMime("", "notas.txt"));
        assertEquals(AttachmentPolicy.Kind.AUDIO, AttachmentPolicy.kindForMime(null, "PTT-202601.opus"));
        assertEquals(AttachmentPolicy.Kind.IMAGE, AttachmentPolicy.kindForMime(null, "IMG-1.webp"));
        assertEquals(AttachmentPolicy.Kind.OTHER, AttachmentPolicy.kindForMime(null, "archivo.xyz"));
    }

    @Test
    public void extensionForMime_mapsKnownTypes() {
        assertEquals("jpg", AttachmentPolicy.extensionForMime("image/jpeg"));
        assertEquals("png", AttachmentPolicy.extensionForMime("image/png"));
        assertEquals("webp", AttachmentPolicy.extensionForMime("image/webp"));
        assertEquals("gif", AttachmentPolicy.extensionForMime("image/gif"));
        assertEquals("pdf", AttachmentPolicy.extensionForMime("application/pdf"));
        assertEquals("txt", AttachmentPolicy.extensionForMime("text/plain"));
        assertEquals("aac", AttachmentPolicy.extensionForMime("audio/aac"));
        assertEquals("amr", AttachmentPolicy.extensionForMime("audio/amr"));
        assertEquals("mp3", AttachmentPolicy.extensionForMime("audio/mpeg"));
        assertEquals("m4a", AttachmentPolicy.extensionForMime("audio/mp4"));
        assertEquals("ogg", AttachmentPolicy.extensionForMime("audio/ogg"));
        assertEquals("opus", AttachmentPolicy.extensionForMime("audio/opus"));
        assertEquals("mp4", AttachmentPolicy.extensionForMime("video/mp4"));
        assertEquals("3gp", AttachmentPolicy.extensionForMime("video/3gpp"));
    }

    @Test
    public void extensionForMime_unknownNeverFallsBackToJpg() {
        assertEquals("bin", AttachmentPolicy.extensionForMime("application/zip"));
        assertEquals("bin", AttachmentPolicy.extensionForMime(null));
    }

    @Test
    public void mimeForExtension_mapsKnownExtensions() {
        assertEquals("image/jpeg", AttachmentPolicy.mimeForExtension("jpg"));
        assertEquals("image/jpeg", AttachmentPolicy.mimeForExtension(".jpeg"));
        assertEquals("image/png", AttachmentPolicy.mimeForExtension("png"));
        assertEquals("image/webp", AttachmentPolicy.mimeForExtension("webp"));
        assertEquals("image/gif", AttachmentPolicy.mimeForExtension("gif"));
        assertEquals("application/pdf", AttachmentPolicy.mimeForExtension("pdf"));
        assertEquals("text/plain", AttachmentPolicy.mimeForExtension("TXT"));
        assertEquals("audio/aac", AttachmentPolicy.mimeForExtension("aac"));
        assertEquals("audio/amr", AttachmentPolicy.mimeForExtension("amr"));
        assertEquals("audio/mpeg", AttachmentPolicy.mimeForExtension("mp3"));
        assertEquals("audio/mp4", AttachmentPolicy.mimeForExtension("m4a"));
        assertEquals("audio/ogg", AttachmentPolicy.mimeForExtension("ogg"));
        assertEquals("audio/opus", AttachmentPolicy.mimeForExtension("opus"));
        assertEquals("video/mp4", AttachmentPolicy.mimeForExtension("mp4"));
        assertEquals("video/3gpp", AttachmentPolicy.mimeForExtension("3gp"));
    }

    @Test
    public void mimeForExtension_unknownIsOctetStream() {
        assertEquals("application/octet-stream", AttachmentPolicy.mimeForExtension("xyz"));
        assertEquals("application/octet-stream", AttachmentPolicy.mimeForExtension(null));
        assertEquals("application/octet-stream", AttachmentPolicy.mimeForExtension(""));
    }

    @Test
    public void extensionForFilename_usesLastDot() {
        assertEquals("pdf", AttachmentPolicy.extensionForFilename("informe.final.PDF"));
        assertEquals("bin", AttachmentPolicy.extensionForFilename("sin_extension"));
        assertEquals("bin", AttachmentPolicy.extensionForFilename(null));
    }

    @Test
    public void sanitizeFilename_removesPathAndInvalidChars() {
        assertEquals("passwd.txt", AttachmentPolicy.sanitizeFilename("../../etc/passwd", "txt"));
        assertEquals("foto.png", AttachmentPolicy.sanitizeFilename("C:\\Users\\me\\foto.png", "bin"));
        assertEquals("informe.pdf",
                AttachmentPolicy.sanitizeFilename("in:for*me?\"<>|.pdf", "bin"));
        assertEquals("limpio.txt",
                AttachmentPolicy.sanitizeFilename("lim\u0000pio\u001f.txt", "txt"));
    }

    @Test
    public void sanitizeFilename_addsExtensionWhenMissing() {
        assertEquals("notas.txt", AttachmentPolicy.sanitizeFilename("notas", "txt"));
        assertEquals("attachment.pdf", AttachmentPolicy.sanitizeFilename("", "pdf"));
        assertEquals("attachment.bin", AttachmentPolicy.sanitizeFilename(null, null));
    }

    @Test
    public void sanitizeFilename_limitsLengthKeepingExtension() {
        StringBuilder longName = new StringBuilder();
        for (int i = 0; i < 200; i++) {
            longName.append('a');
        }
        String sanitized = AttachmentPolicy.sanitizeFilename(longName + ".txt", "bin");
        assertTrue(sanitized.length() <= 120);
        assertTrue(sanitized.endsWith(".txt"));
    }

    @Test
    public void maxBytes_defaultsPerKind() {
        assertEquals(5L * AttachmentPolicy.MB, AttachmentPolicy.getMaxBytes(AttachmentPolicy.Kind.IMAGE));
        assertEquals(20L * AttachmentPolicy.MB, AttachmentPolicy.getMaxBytes(AttachmentPolicy.Kind.DOCUMENT));
        assertEquals(16L * AttachmentPolicy.MB, AttachmentPolicy.getMaxBytes(AttachmentPolicy.Kind.AUDIO));
        assertEquals(16L * AttachmentPolicy.MB, AttachmentPolicy.getMaxBytes(AttachmentPolicy.Kind.VIDEO));
        assertEquals(0L, AttachmentPolicy.getMaxBytes(AttachmentPolicy.Kind.OTHER));
    }

    @Test
    public void maxBytes_clampsLowerBoundForEnabledKinds() {
        AttachmentPolicy.setMaxBytes(AttachmentPolicy.Kind.IMAGE, 0L);
        assertEquals(AttachmentPolicy.MIN_ENABLED_BYTES,
                AttachmentPolicy.getMaxBytes(AttachmentPolicy.Kind.IMAGE));

        AttachmentPolicy.setMaxBytes(AttachmentPolicy.Kind.AUDIO, -1234L);
        assertEquals(AttachmentPolicy.MIN_ENABLED_BYTES,
                AttachmentPolicy.getMaxBytes(AttachmentPolicy.Kind.AUDIO));
    }

    @Test
    public void maxBytes_clampsUpperBound() {
        AttachmentPolicy.setMaxBytes(AttachmentPolicy.Kind.DOCUMENT, 500L * AttachmentPolicy.MB);
        assertEquals(AttachmentPolicy.HARD_MAX_BYTES,
                AttachmentPolicy.getMaxBytes(AttachmentPolicy.Kind.DOCUMENT));

        AttachmentPolicy.setMaxBytes(AttachmentPolicy.Kind.OTHER, 500L * AttachmentPolicy.MB);
        assertEquals(AttachmentPolicy.HARD_MAX_BYTES,
                AttachmentPolicy.getMaxBytes(AttachmentPolicy.Kind.OTHER));
    }

    @Test
    public void maxBytes_allowsDisablingOtherAndConfiguringIt() {
        assertEquals(0L, AttachmentPolicy.getMaxBytes(AttachmentPolicy.Kind.OTHER));
        AttachmentPolicy.setMaxBytes(AttachmentPolicy.Kind.OTHER, 20L * AttachmentPolicy.MB);
        assertEquals(20L * AttachmentPolicy.MB,
                AttachmentPolicy.getMaxBytes(AttachmentPolicy.Kind.OTHER));
        AttachmentPolicy.setMaxBytes(AttachmentPolicy.Kind.OTHER, 0L);
        assertEquals(0L, AttachmentPolicy.getMaxBytes(AttachmentPolicy.Kind.OTHER));
    }

    @Test
    public void maxBase64Bytes_defaultAndClamp() {
        assertEquals(8L * AttachmentPolicy.MB, AttachmentPolicy.getMaxBase64Bytes());

        AttachmentPolicy.setMaxBase64Bytes(2L * AttachmentPolicy.MB);
        assertEquals(2L * AttachmentPolicy.MB, AttachmentPolicy.getMaxBase64Bytes());

        AttachmentPolicy.setMaxBase64Bytes(500L * AttachmentPolicy.MB);
        assertEquals(AttachmentPolicy.HARD_MAX_BYTES, AttachmentPolicy.getMaxBase64Bytes());
    }

    @Test
    public void isAccepted_acceptsImageDocumentAndAudio() {
        assertTrue(AttachmentPolicy.isAccepted("image/jpeg", "foto.jpg"));
        assertTrue(AttachmentPolicy.isAccepted("application/pdf", "informe.pdf"));
        assertTrue(AttachmentPolicy.isAccepted("text/plain", "notas.txt"));
        assertTrue(AttachmentPolicy.isAccepted("audio/ogg", "PTT-1.opus"));
    }

    @Test
    public void isAccepted_rejectsUnknownAndVideoAlways() {
        assertFalse(AttachmentPolicy.isAccepted("application/zip", "paquete.zip"));
        assertFalse(AttachmentPolicy.isAccepted("video/mp4", "clip.mp4"));
        assertFalse(AttachmentPolicy.isAccepted("video/3gpp", "clip.3gp"));
        assertFalse(AttachmentPolicy.isAccepted(null, "archivo.xyz"));
    }

    @Test
    public void isAccepted_infersMimeFromFilename() {
        assertTrue(AttachmentPolicy.isAccepted(null, "informe.PDF"));
        assertTrue(AttachmentPolicy.isAccepted("", "notas.txt"));
    }

    @Test
    public void isAccepted_otherIsAlwaysRejectedEvenWithLimit() {
        AttachmentPolicy.setMaxBytes(AttachmentPolicy.Kind.OTHER, 20L * AttachmentPolicy.MB);
        AttachmentPolicy.setMaxBytes(AttachmentPolicy.Kind.VIDEO, 16L * AttachmentPolicy.MB);

        assertFalse(AttachmentPolicy.isAccepted("application/zip", "paquete.zip"));
        assertFalse(AttachmentPolicy.isAccepted("video/mp4", "clip.mp4"));
        assertFalse(AttachmentPolicy.isAccepted("video/3gpp", "clip.3gp"));
    }

    @Test
    public void resolveMime_unknownMimeFallsBackToExtension() {
        assertEquals("application/pdf",
                AttachmentPolicy.resolveMime("application/x-pdf", "informe.pdf"));
        assertEquals("image/png",
                AttachmentPolicy.resolveMime("application/x-unknown", "foto.PNG"));
        assertEquals("audio/opus",
                AttachmentPolicy.resolveMime("binary/octet-stream", "PTT-1.opus"));
    }

    @Test
    public void resolveMime_keepsUnknownMimeWhenExtensionIsUnknown() {
        assertEquals("application/x-pdf", AttachmentPolicy.resolveMime("application/x-pdf", null));
        assertEquals("application/x-pdf",
                AttachmentPolicy.resolveMime("application/x-pdf", "archivo.xyz"));
        assertEquals("application/octet-stream", AttachmentPolicy.resolveMime(null, "archivo.xyz"));
    }

    @Test
    public void resolveMime_knownMimeWinsOverExtension() {
        assertEquals("image/png", AttachmentPolicy.resolveMime("image/png", "foto.jpg"));
    }

    @Test
    public void filenameForExtension_keepsNameAndExtensionConsistent() {
        assertEquals("informe.final.pdf",
                AttachmentPolicy.filenameForExtension("informe.final.PDF", "pdf"));
        // El nombre del proveedor dice .txt pero el MIME manda: el archivo real es PDF.
        assertEquals("notas.pdf",
                AttachmentPolicy.filenameForExtension("notas.txt", "pdf"));
        assertEquals("attachment.opus",
                AttachmentPolicy.filenameForExtension(null, "opus"));
        assertTrue(AttachmentPolicy.filenameForExtension("sin_extension", "txt")
                .endsWith(".txt"));
    }

    @Test
    public void storedFileName_matchesReportedExtension() {
        assertEquals("3f2504e0-4f89-11d3-9a0c-0305e82c3301.pdf",
                AttachmentPolicy.storedFileName(
                        "3f2504e0-4f89-11d3-9a0c-0305e82c3301", "PDF"));
        assertEquals("id.bin", AttachmentPolicy.storedFileName("id", null));
    }

    @Test
    public void clampLimitBytes_respectsPerKindRanges() {
        assertEquals(AttachmentPolicy.MIN_ENABLED_BYTES,
                AttachmentPolicy.clampLimitBytes(AttachmentPolicy.Kind.IMAGE, 0L));
        assertEquals(AttachmentPolicy.IMAGE_MAX_BYTES,
                AttachmentPolicy.clampLimitBytes(AttachmentPolicy.Kind.IMAGE, 50L * AttachmentPolicy.MB));
        assertEquals(AttachmentPolicy.DOCUMENT_MAX_BYTES,
                AttachmentPolicy.clampLimitBytes(AttachmentPolicy.Kind.DOCUMENT, 500L * AttachmentPolicy.MB));
        assertEquals(AttachmentPolicy.AUDIO_MAX_BYTES,
                AttachmentPolicy.clampLimitBytes(AttachmentPolicy.Kind.AUDIO, 32L * AttachmentPolicy.MB));
        assertEquals(AttachmentPolicy.MIN_ENABLED_BYTES,
                AttachmentPolicy.clampLimitBytes(AttachmentPolicy.Kind.AUDIO, -1L));
        assertEquals(3L * AttachmentPolicy.MB,
                AttachmentPolicy.clampLimitBytes(AttachmentPolicy.Kind.IMAGE, 3L * AttachmentPolicy.MB));
        assertEquals(0L,
                AttachmentPolicy.clampLimitBytes(AttachmentPolicy.Kind.OTHER, -1L));
        assertEquals(AttachmentPolicy.OTHER_MAX_BYTES,
                AttachmentPolicy.clampLimitBytes(AttachmentPolicy.Kind.OTHER, 50L * AttachmentPolicy.MB));
        assertEquals(AttachmentPolicy.VIDEO_MAX_BYTES,
                AttachmentPolicy.clampLimitBytes(AttachmentPolicy.Kind.VIDEO, 50L * AttachmentPolicy.MB));
    }

    @Test
    public void base64Cap_isTwentyMegabytesWithEightMegabyteDefault() {
        assertEquals(20L * AttachmentPolicy.MB, AttachmentPolicy.BASE64_MAX_BYTES);
        assertEquals(8L * AttachmentPolicy.MB, AttachmentPolicy.getMaxBase64Bytes());
        assertEquals(AttachmentPolicy.BASE64_MAX_BYTES,
                AttachmentPolicy.clampBase64LimitBytes(50L * AttachmentPolicy.MB));
    }

    @Test
    public void clampBase64LimitBytes_respectsRange() {
        assertEquals(AttachmentPolicy.BASE64_MIN_BYTES,
                AttachmentPolicy.clampBase64LimitBytes(0L));
        assertEquals(AttachmentPolicy.BASE64_MAX_BYTES,
                AttachmentPolicy.clampBase64LimitBytes(500L * AttachmentPolicy.MB));
        assertEquals(8L * AttachmentPolicy.MB,
                AttachmentPolicy.clampBase64LimitBytes(8L * AttachmentPolicy.MB));
    }

    @Test
    public void toMegabytes_roundsToNearestWholeMegabyte() {
        assertEquals(0, AttachmentPolicy.toMegabytes(0L));
        assertEquals(5, AttachmentPolicy.toMegabytes(5L * AttachmentPolicy.MB));
        assertEquals(5, AttachmentPolicy.toMegabytes(5L * AttachmentPolicy.MB + 100L));
        assertEquals(6, AttachmentPolicy.toMegabytes(5L * AttachmentPolicy.MB + 900L * 1024L));
    }
}
