package com.parishod.watomagic.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import com.parishod.watomagic.service.NotificationService.ReplyAction;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Contrato de la decisión de respuesta: los grupos siempre ejecutan el provider (observación),
 * el toggle decide si además pueden responder, y un fallo de grupo nunca envía nada.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class NotificationServiceTest {

    @Test
    public void directMessage_keepsCurrentReplyFlow() {
        assertEquals(ReplyAction.SEND, NotificationService.decideReplyAction(false, true, false));
        assertEquals(ReplyAction.SEND, NotificationService.decideReplyAction(false, true, true));
        assertEquals(ReplyAction.SEND, NotificationService.decideReplyAction(false, false, false));
        assertEquals(ReplyAction.SEND, NotificationService.decideReplyAction(false, false, true));
    }

    @Test
    public void groupWithBotJs_toggleOff_isObservedNotReplied() {
        assertEquals(ReplyAction.OBSERVE, NotificationService.decideReplyAction(true, true, false));
    }

    @Test
    public void groupWithBotJs_toggleOn_allowsReply() {
        assertEquals(ReplyAction.REPLY, NotificationService.decideReplyAction(true, true, true));
    }

    @Test
    public void groupWithNonBotJsProvider_toggleOff_isDropped() {
        assertEquals(ReplyAction.DROP, NotificationService.decideReplyAction(true, false, false));
    }

    @Test
    public void groupWithNonBotJsProvider_toggleOn_allowsReply() {
        // Static/OpenAI también respetan "All Messages"; solo responden con texto explícito.
        assertEquals(ReplyAction.REPLY, NotificationService.decideReplyAction(true, false, true));
    }

    @Test
    public void groupReplyCallback_sendsOnlyOnSuccess() {
        AtomicReference<String> sent = new AtomicReference<>();

        NotificationService.groupReplyCallback(reply -> sent.set(reply)).onFailure("KEEP");
        assertNull(sent.get());

        NotificationService.groupReplyCallback(reply -> sent.set(reply)).onSuccess("hola");
        assertEquals("hola", sent.get());

        // Un fallo posterior no dispara envío
        sent.set(null);
        NotificationService.groupReplyCallback(reply -> sent.set(reply)).onFailure("Rate limit exceeded");
        assertNull(sent.get());
    }

    @Test
    public void groupReplyCallback_ignoresEmptyReply() {
        AtomicReference<String> sent = new AtomicReference<>();

        NotificationService.groupReplyCallback(reply -> sent.set(reply)).onSuccess("");
        assertNull(sent.get());

        NotificationService.groupReplyCallback(reply -> sent.set(reply)).onSuccess("   ");
        assertNull(sent.get());
    }

    @Test
    public void groupReplyCallback_skipSendsNothing() {
        AtomicReference<String> sent = new AtomicReference<>();

        NotificationService.groupReplyCallback(reply -> sent.set(reply)).onSkip();

        assertNull(sent.get());
    }

    @Test
    public void directReplyCallback_skipDoesNotSendOrFallback() {
        AtomicReference<String> sent = new AtomicReference<>();
        AtomicReference<String> fallback = new AtomicReference<>();

        NotificationService.directReplyCallback(sent::set, fallback::set).onSkip();

        assertNull(sent.get());
        assertNull(fallback.get());
    }

    @Test
    public void directReplyCallback_failureSendsFallbackOnly() {
        AtomicReference<String> sent = new AtomicReference<>();
        AtomicReference<String> fallback = new AtomicReference<>();

        NotificationService.directReplyCallback(sent::set, error -> fallback.set("fallback-seguro"))
                .onFailure("timeout");

        assertNull(sent.get());
        assertEquals("fallback-seguro", fallback.get());
    }

    @Test
    public void directReplyCallback_successSendsReplyOnly() {
        AtomicReference<String> sent = new AtomicReference<>();
        AtomicReference<String> fallback = new AtomicReference<>();

        NotificationService.directReplyCallback(sent::set, fallback::set).onSuccess("hola");

        assertEquals("hola", sent.get());
        assertNull(fallback.get());
    }

    @Test
    public void safeFallbackMessage_replacesBlankAndLegacyUhm() {
        String safe = "mensaje seguro";

        assertEquals(safe, NotificationService.safeFallbackMessage(null, safe));
        assertEquals(safe, NotificationService.safeFallbackMessage("   ", safe));
        assertEquals(safe, NotificationService.safeFallbackMessage(
                "Uhm.. parece que algo falló. Vuelve a intentarlo!", safe));
        assertEquals(safe, NotificationService.safeFallbackMessage(
                "UHM, algo FALLÓ de nuevo", safe));
    }

    @Test
    public void safeFallbackMessage_keepsNormalConfiguredText() {
        assertEquals("Estoy ocupado, te respondo luego.",
                NotificationService.safeFallbackMessage(
                        "Estoy ocupado, te respondo luego.", "mensaje seguro"));
    }

    @Test
    public void sanitizeReplyText_keepsNormalAndMultilineText() {
        String text = "Hola:\nlínea 1\nlínea 2";
        assertEquals(text, NotificationService.sanitizeReplyText(text));
        assertNull(NotificationService.sanitizeReplyText(null));
        assertNull(NotificationService.sanitizeReplyText("  \n\t "));
    }

    @Test
    public void sanitizeReplyText_truncatesToMaxWithIndicator() {
        String longText = "a".repeat(NotificationService.MAX_REPLY_LENGTH + 100);

        String sanitized = NotificationService.sanitizeReplyText(longText);

        assertEquals(NotificationService.MAX_REPLY_LENGTH, sanitized.length());
        assertEquals("…", sanitized.substring(sanitized.length() - 1));
    }

    @Test
    public void sanitizeReplyText_doesNotSplitSurrogatePair() {
        int highSurrogateIndex = NotificationService.MAX_REPLY_LENGTH - 2;
        String text = "a".repeat(highSurrogateIndex) + "😀" + "b".repeat(100);

        String sanitized = NotificationService.sanitizeReplyText(text);

        assertEquals("a".repeat(highSurrogateIndex) + "…", sanitized);
        assertEquals(NotificationService.MAX_REPLY_LENGTH - 1, sanitized.length());
    }

    @Test
    public void botFallbackResource_isFriendlyAndSafe() throws Exception {
        String fallback = org.robolectric.RuntimeEnvironment.getApplication()
                .getString(com.parishod.watomagic.R.string.bot_fallback_message);
        String lower = fallback.toLowerCase(java.util.Locale.ROOT);

        org.junit.Assert.assertFalse(fallback.trim().isEmpty());
        org.junit.Assert.assertFalse(lower.contains("uhm"));
        org.junit.Assert.assertFalse(lower.contains("falló"));
        org.junit.Assert.assertFalse(lower.contains("fallo"));
        org.junit.Assert.assertFalse(lower.contains("error"));
        org.junit.Assert.assertFalse(lower.contains("watomagic"));
        org.junit.Assert.assertFalse(lower.contains("gancio"));
    }
}
