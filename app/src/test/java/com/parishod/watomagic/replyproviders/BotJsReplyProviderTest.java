package com.parishod.watomagic.replyproviders;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import androidx.annotation.NonNull;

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

        @Override
        public void onSuccess(@NonNull String reply) {
            success = reply;
        }

        @Override
        public void onFailure(@NonNull String error) {
            failure = error;
        }
    }

    @Test
    public void dispatchAction_keep_reportsFailureKeep() {
        RecordingCallback callback = new RecordingCallback();
        JsonObject response = new JsonObject();
        response.addProperty("action", "KEEP");

        BotJsReplyProvider.dispatchAction("KEEP", response, callback);

        assertEquals("KEEP", callback.failure);
        assertNull(callback.success);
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
