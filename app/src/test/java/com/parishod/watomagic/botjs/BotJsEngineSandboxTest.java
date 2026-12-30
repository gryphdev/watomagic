package com.parishod.watomagic.botjs;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import android.app.Notification;
import android.os.Process;
import android.os.UserHandle;
import android.service.notification.StatusBarNotification;

import androidx.core.app.NotificationCompat;

import com.parishod.watomagic.replyproviders.model.AttachmentInfo;
import com.parishod.watomagic.replyproviders.model.NotificationData;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mozilla.javascript.Context;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;

/**
 * Pruebas del sandbox de Rhino, del deadline de instrucciones y del JSON de notificación.
 * No ejecutan la API de Android (solo el motor).
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class BotJsEngineSandboxTest {

    @Test
    public void exampleBotIsEs5AndParsesWithRhino() throws Exception {
        String source = readExampleBot();

        // ES5 síncrono: ni async/await, ni ??, ni optional chaining.
        assertFalse("example-bot.js no debe usar async", source.contains("async "));
        assertFalse("example-bot.js no debe usar await", source.contains("await "));
        assertFalse("example-bot.js no debe usar ??", source.contains("??"));
        assertFalse("example-bot.js no debe usar optional chaining", source.contains("?."));

        BotJsEngine.evaluateSandboxed(source, 5_000);

        assertTrue(source.contains("function processNotification"));
        // El ejemplo no puede depender de notification.kind para clasificar documentos.
        assertTrue(source.contains("function resolveKind"));
    }

    @Test
    public void sandboxBlocksJavaPackagesAndReflection() {
        assertBlocked("Packages");
        assertBlocked("java.lang.System");
        assertBlocked("javax.crypto.Cipher");
        assertBlocked("new java.io.File('/etc/passwd')");
        assertBlocked("java.lang.System.exit(0)");
        assertBlocked("Packages.java.lang.Runtime.getRuntime().exec('id')");
        assertBlocked("importClass(java.lang.System)");
        assertBlocked("importPackage(java.io)");

        assertEquals("undefined", Context.toString(
                BotJsEngine.evaluateSandboxed("typeof getClass", 1_000)));
        assertEquals("undefined", Context.toString(
                BotJsEngine.evaluateSandboxed("typeof Console", 1_000)));
    }

    @Test
    public void sandboxStillAllowsPlainJavaScript() {
        Object result = BotJsEngine.evaluateSandboxed(
                "var x = [1, 2, 3].map(function (v) { return v * 2; }); x.join(',');", 1_000);
        assertEquals("2,4,6", Context.toString(result));
    }

    @Test
    public void infiniteLoopIsStoppedByInstructionDeadline() {
        long start = System.currentTimeMillis();
        try {
            BotJsEngine.evaluateSandboxed("while (true) { }", 300);
            fail("while(true) must be interrupted by the instruction deadline");
        } catch (BotJsEngine.ScriptTimeoutError expected) {
            long elapsed = System.currentTimeMillis() - start;
            assertTrue("timeout took too long: " + elapsed + "ms", elapsed < 5_000);
        }
    }

    @Test
    public void notificationJsonEscapesControlCharacters() throws Exception {
        Notification notification = new Notification();
        notification.extras.putCharSequence("android.title", "linea1\tlinea2\nlinea3 \"q\" \\x");
        notification.extras.putCharSequence("android.text", "cuerpo\bcon\ftodo");

        StatusBarNotification sbn = mock(StatusBarNotification.class);
        when(sbn.getNotification()).thenReturn(notification);
        when(sbn.getId()).thenReturn(7);
        when(sbn.getPackageName()).thenReturn("com.example");
        when(sbn.getPostTime()).thenReturn(1234L);

        AttachmentInfo attachment = new AttachmentInfo("att-1", "application/pdf", 10L,
                AttachmentInfo.SourceType.URI, null, null,
                "informe.pdf", "pdf", "DOCUMENT", "notification");
        NotificationData data = new NotificationData(sbn, null, null, "",
                Collections.singletonList(attachment), false);

        String raw = BotJsEngine.BotNotificationMapper.toJson(data);
        JSONObject json = new JSONObject(raw);

        assertTrue(json.getString("id").startsWith("wm1-"));
        assertEquals("com.example", json.getString("appPackage"));
        assertEquals("linea1\tlinea2\nlinea3 \"q\" \\x", json.getString("title"));
        assertEquals("cuerpo\bcon\ftodo", json.getString("body"));
        assertEquals(1234L, json.getLong("timestamp"));

        JSONObject sentAttachment = json.getJSONArray("attachments").getJSONObject(0);
        assertEquals("att-1", sentAttachment.getString("id"));
        assertEquals("DOCUMENT", sentAttachment.getString("kind"));
        assertFalse(sentAttachment.has("thumbnailBase64"));
        assertFalse(sentAttachment.getBoolean("hasThumbnail"));
    }

    @Test
    public void notificationJsonUsesBigTextWithLineBreaks() throws Exception {
        Notification notification = new Notification();
        notification.extras.putCharSequence("android.title", "Evento");
        notification.extras.putCharSequence("android.text", "resumen corto");
        notification.extras.putCharSequence(
                "android.bigText", "Venite al evento\nSábado 20 hs\nLugar: Centro");

        StatusBarNotification sbn = mock(StatusBarNotification.class);
        when(sbn.getNotification()).thenReturn(notification);
        when(sbn.getPackageName()).thenReturn("com.example");

        NotificationData data = new NotificationData(sbn, null, null, "",
                Collections.emptyList(), false);
        JSONObject json = new JSONObject(BotJsEngine.BotNotificationMapper.toJson(data));

        assertEquals("Venite al evento\nSábado 20 hs\nLugar: Centro", json.getString("body"));
    }

    @Test
    public void notificationJsonIncludesThumbnailWhenPresent() throws Exception {
        Notification notification = new Notification();
        StatusBarNotification sbn = mock(StatusBarNotification.class);
        when(sbn.getNotification()).thenReturn(notification);
        when(sbn.getPackageName()).thenReturn("com.example");

        AttachmentInfo attachment = new AttachmentInfo("img-1", "image/jpeg", 10L,
                AttachmentInfo.SourceType.BITMAP, null, "dGh1bWI=",
                "foto.jpg", "jpg", "IMAGE", "notification");
        NotificationData data = new NotificationData(sbn, null, null, "",
                Collections.singletonList(attachment), false);

        JSONObject json = new JSONObject(BotJsEngine.BotNotificationMapper.toJson(data));
        JSONObject sentAttachment = json.getJSONArray("attachments").getJSONObject(0);
        assertEquals("dGh1bWI=", sentAttachment.getString("thumbnailBase64"));
        assertTrue(sentAttachment.getBoolean("hasThumbnail"));
    }

    @Test
    public void notificationJsonIncludesUserMetadataAndPreservesFields() throws Exception {
        Notification notification = new Notification();
        notification.extras.putCharSequence("android.title", "Chat de trabajo");
        notification.extras.putCharSequence("android.text", "Hola");

        UserHandle workUser = mock(UserHandle.class);

        StatusBarNotification sbn = mock(StatusBarNotification.class);
        when(sbn.getNotification()).thenReturn(notification);
        when(sbn.getId()).thenReturn(9);
        when(sbn.getPackageName()).thenReturn("com.whatsapp");
        when(sbn.getPostTime()).thenReturn(5678L);
        when(sbn.getUser()).thenReturn(workUser);
        when(sbn.getUserId()).thenReturn(10);

        AttachmentInfo attachment = new AttachmentInfo("att-2", "text/plain", 5L,
                AttachmentInfo.SourceType.URI, null, null,
                "nota.txt", "txt", "DOCUMENT", "notification");
        NotificationData data = new NotificationData(sbn, null, null, "",
                Collections.singletonList(attachment), true, true);

        JSONObject json = new JSONObject(BotJsEngine.BotNotificationMapper.toJson(data));

        assertTrue(json.getString("id").startsWith("wm1-"));
        assertEquals("com.whatsapp", json.getString("appPackage"));
        assertEquals("Chat de trabajo", json.getString("title"));
        assertEquals("Hola", json.getString("body"));
        assertEquals(5678L, json.getLong("timestamp"));
        assertTrue(json.getBoolean("isGroup"));
        assertTrue(json.getBoolean("isMediaPlaceholder"));
        assertEquals(10, json.getInt("userId"));
        assertTrue(json.getBoolean("isWorkProfile"));
        assertEquals(1, json.getJSONArray("attachments").length());
        assertEquals("att-2",
                json.getJSONArray("attachments").getJSONObject(0).getString("id"));
    }

    @Test
    public void notificationJsonFallsBackToCurrentUserWhenNotificationUserIsNull() throws Exception {
        Notification notification = new Notification();
        StatusBarNotification sbn = mock(StatusBarNotification.class);
        when(sbn.getNotification()).thenReturn(notification);
        when(sbn.getPackageName()).thenReturn("com.example");
        // getUser() no stubbeado: Mockito devuelve null (mocks legados).

        NotificationData data = new NotificationData(sbn, null, null, "",
                Collections.emptyList(), false, false);
        JSONObject json = new JSONObject(BotJsEngine.BotNotificationMapper.toJson(data));

        assertEquals(0, json.getInt("userId"));
        assertFalse(json.getBoolean("isWorkProfile"));
    }

    @Test
    public void notificationJsonMarksCurrentUserAsNotWorkProfile() throws Exception {
        StatusBarNotification sbn = mock(StatusBarNotification.class);
        when(sbn.getNotification()).thenReturn(new Notification());
        when(sbn.getPackageName()).thenReturn("com.example");
        when(sbn.getUser()).thenReturn(Process.myUserHandle());
        when(sbn.getUserId()).thenReturn(0);

        NotificationData data = new NotificationData(sbn, null, null, "",
                Collections.emptyList(), false, false);
        JSONObject json = new JSONObject(BotJsEngine.BotNotificationMapper.toJson(data));

        assertEquals(0, json.getInt("userId"));
        assertFalse(json.getBoolean("isWorkProfile"));
    }

    @Test
    public void notificationJsonMessagingStyleUsesCurrentCaptionAndTimestamp() throws Exception {
        android.content.Context context = RuntimeEnvironment.getApplication();
        NotificationCompat.MessagingStyle style = new NotificationCompat.MessagingStyle("Yo")
                .addMessage("caption vieja", 1_000L, "Juan")
                .addMessage("caption actual", 2_000L, "Juan");
        Notification notification = new NotificationCompat.Builder(context, "test")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Chat")
                .setStyle(style)
                .build();
        notification.extras.putCharSequence(Notification.EXTRA_BIG_TEXT, "big text viejo");
        notification.extras.putCharSequence(Notification.EXTRA_TEXT, "texto viejo");

        StatusBarNotification sbn = mock(StatusBarNotification.class);
        when(sbn.getNotification()).thenReturn(notification);
        when(sbn.getPackageName()).thenReturn("com.whatsapp");
        when(sbn.getId()).thenReturn(1);
        when(sbn.getKey()).thenReturn("0|com.whatsapp|1|null|0");
        when(sbn.getPostTime()).thenReturn(500L);
        when(sbn.getUserId()).thenReturn(0);

        NotificationData data = new NotificationData(sbn, null, null, "",
                Collections.emptyList(), false);
        JSONObject json = new JSONObject(BotJsEngine.BotNotificationMapper.toJson(data));

        assertEquals("caption actual", json.getString("body"));
        assertEquals(2_000L, json.getLong("timestamp"));
    }

    @Test
    public void notificationJsonCurrentMessageWithoutTextUsesEmptyBody() throws Exception {
        android.content.Context context = RuntimeEnvironment.getApplication();
        NotificationCompat.MessagingStyle style = new NotificationCompat.MessagingStyle("Yo")
                .addMessage("texto de mensaje anterior", 1_000L, "Juan")
                .addMessage(new NotificationCompat.MessagingStyle.Message(
                        "", 2_000L, "Juan"));
        Notification notification = new NotificationCompat.Builder(context, "test")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setStyle(style)
                .build();
        notification.extras.putCharSequence(Notification.EXTRA_BIG_TEXT, "big text viejo");
        notification.extras.putCharSequence(Notification.EXTRA_TEXT, "texto viejo");

        StatusBarNotification sbn = mock(StatusBarNotification.class);
        when(sbn.getNotification()).thenReturn(notification);
        when(sbn.getPackageName()).thenReturn("com.whatsapp");
        when(sbn.getPostTime()).thenReturn(500L);

        NotificationData data = new NotificationData(sbn, null, null, "",
                Collections.emptyList(), false);
        JSONObject json = new JSONObject(BotJsEngine.BotNotificationMapper.toJson(data));

        assertEquals("", json.getString("body"));
        assertEquals(2_000L, json.getLong("timestamp"));
    }

    @Test
    public void notificationIdAndTimestampAreStableUniqueStringValues() throws Exception {
        StatusBarNotification first = simpleSbn("primer mensaje", 1_000L);
        NotificationData firstData = new NotificationData(first, null, null, "",
                Collections.emptyList(), false);
        JSONObject firstA = new JSONObject(BotJsEngine.BotNotificationMapper.toJson(firstData));
        JSONObject firstB = new JSONObject(BotJsEngine.BotNotificationMapper.toJson(firstData));

        String firstId = firstA.getString("id");
        assertEquals(firstId, firstB.getString("id"));
        assertTrue(firstId.startsWith("wm1-"));
        assertTrue(firstId.length() <= 128);
        assertFalse("1".equals(firstId));
        assertEquals(1_000L, firstA.getLong("timestamp"));

        StatusBarNotification second = simpleSbn("segundo mensaje", 2_000L);
        NotificationData secondData = new NotificationData(second, null, null, "",
                Collections.emptyList(), false);
        JSONObject secondJson = new JSONObject(BotJsEngine.BotNotificationMapper.toJson(secondData));
        String secondId = secondJson.getString("id");

        assertFalse(firstId.equals(secondId));
        assertFalse(firstA.getLong("timestamp") == secondJson.getLong("timestamp"));
        assertEquals(2_000L, secondJson.getLong("timestamp"));

        // Mismo id/key y mismo timestamp, pero actualización con otro mensaje: cambia el id.
        StatusBarNotification edited = simpleSbn("mensaje editado", 1_000L);
        JSONObject editedJson = new JSONObject(BotJsEngine.BotNotificationMapper.toJson(
                new NotificationData(edited, null, null, "", Collections.emptyList(), false)));
        assertFalse(firstId.equals(editedJson.getString("id")));
    }

    private static StatusBarNotification simpleSbn(String body, long postTime) {
        Notification notification = new Notification();
        notification.extras.putCharSequence("android.title", "Chat");
        notification.extras.putCharSequence("android.text", body);

        StatusBarNotification sbn = mock(StatusBarNotification.class);
        when(sbn.getNotification()).thenReturn(notification);
        when(sbn.getPackageName()).thenReturn("com.whatsapp");
        when(sbn.getId()).thenReturn(1);
        when(sbn.getKey()).thenReturn("0|com.whatsapp|1|null|0");
        when(sbn.getPostTime()).thenReturn(postTime);
        when(sbn.getUserId()).thenReturn(0);
        return sbn;
    }

    private static void assertBlocked(String source) {
        try {
            Object result = BotJsEngine.evaluateSandboxed(source, 1_000);
            fail("Script should be blocked but returned: " + Context.toString(result));
        } catch (AssertionError e) {
            throw e;
        } catch (Throwable expected) {
            // ReferenceError / EvaluatorException / etc.
            assertNotNull(expected.getMessage());
        }
    }

    private static String readExampleBot() throws Exception {
        File file = new File("src/main/assets/example-bot.js");
        if (!file.isFile()) {
            file = new File("../app/src/main/assets/example-bot.js");
        }
        assertTrue("example-bot.js not found at " + file.getAbsolutePath(), file.isFile());
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }
}
