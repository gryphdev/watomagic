package com.parishod.watomagic.replyproviders;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;

import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.parishod.watomagic.botjs.RateLimiter;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class BotJsReplyProviderTest {

    private static final class RecordingCallback implements ReplyProvider.ReplyCallback {
        String success;
        String failure;
        boolean skipped;

        @Override
        public void onSuccess(@NonNull String reply) {
            success = reply;
        }

        @Override
        public void onFailure(@NonNull String error) {
            failure = error;
        }

        @Override
        public void onSkip() {
            skipped = true;
        }
    }

    @Test
    public void dispatchAction_keep_skipsWithoutFailure() {
        RecordingCallback callback = new RecordingCallback();
        JsonObject response = new JsonObject();
        response.addProperty("action", "KEEP");

        BotJsReplyProvider.dispatchAction("KEEP", response, callback);

        assertTrue(callback.skipped);
        assertNull(callback.failure);
        assertNull(callback.success);
    }

    @Test
    public void dispatchAction_dismissAndSnooze_skipWithoutFailure() {
        JsonObject response = new JsonObject();
        response.addProperty("action", "DISMISS");

        RecordingCallback dismissCallback = new RecordingCallback();
        BotJsReplyProvider.dispatchAction("DISMISS", response, dismissCallback);
        assertTrue(dismissCallback.skipped);
        assertNull(dismissCallback.failure);

        RecordingCallback snoozeCallback = new RecordingCallback();
        BotJsReplyProvider.dispatchAction("SNOOZE", response, snoozeCallback);
        assertTrue(snoozeCallback.skipped);
        assertNull(snoozeCallback.failure);
    }

    @Test
    public void dispatchAction_reply_reportsSuccessWithText() {
        RecordingCallback callback = new RecordingCallback();
        JsonObject response = new JsonObject();
        response.addProperty("action", "REPLY");
        response.addProperty("replyText", "hola");

        BotJsReplyProvider.dispatchAction("REPLY", response, callback);

        assertEquals("hola", callback.success);
        assertNull(callback.failure);
        assertFalse(callback.skipped);
    }

    @Test
    public void dispatchAction_replyMissingEmptyOrBlank_skipsWithoutFailure() {
        JsonObject missing = new JsonObject();
        RecordingCallback missingCallback = new RecordingCallback();
        BotJsReplyProvider.dispatchAction("REPLY", missing, missingCallback);
        assertTrue(missingCallback.skipped);
        assertNull(missingCallback.failure);

        JsonObject nullText = new JsonObject();
        nullText.add("replyText", JsonNull.INSTANCE);
        RecordingCallback nullCallback = new RecordingCallback();
        BotJsReplyProvider.dispatchAction("REPLY", nullText, nullCallback);
        assertTrue(nullCallback.skipped);
        assertNull(nullCallback.failure);

        JsonObject empty = new JsonObject();
        empty.addProperty("replyText", "");
        RecordingCallback emptyCallback = new RecordingCallback();
        BotJsReplyProvider.dispatchAction("REPLY", empty, emptyCallback);
        assertTrue(emptyCallback.skipped);
        assertNull(emptyCallback.failure);

        JsonObject blank = new JsonObject();
        blank.addProperty("replyText", "   \n\t ");
        RecordingCallback blankCallback = new RecordingCallback();
        BotJsReplyProvider.dispatchAction("REPLY", blank, blankCallback);
        assertTrue(blankCallback.skipped);
        assertNull(blankCallback.failure);
    }

    @Test
    public void dispatchAction_unknownAction_isFailure() {
        RecordingCallback callback = new RecordingCallback();
        JsonObject response = new JsonObject();
        response.addProperty("action", "EXPLODE");

        BotJsReplyProvider.dispatchAction("EXPLODE", response, callback);

        assertNull(callback.success);
        assertFalse(callback.skipped);
        assertTrue(callback.failure.contains("Unknown action"));
    }

    @Test
    public void rateLimiterFor_usesSeparateBudgetForGroups() {
        RateLimiter group = BotJsReplyProvider.rateLimiterFor(true);
        RateLimiter direct = BotJsReplyProvider.rateLimiterFor(false);

        // Presupuestos independientes: una ráfaga de grupos no consume el de directos
        assertNotSame(direct, group);
        assertSame(group, BotJsReplyProvider.rateLimiterFor(true));
        assertSame(direct, BotJsReplyProvider.rateLimiterFor(false));
    }
}
