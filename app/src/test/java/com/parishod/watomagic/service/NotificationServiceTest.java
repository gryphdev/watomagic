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
}
