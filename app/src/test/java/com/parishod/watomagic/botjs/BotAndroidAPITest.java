package com.parishod.watomagic.botjs;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.app.Notification;
import android.content.Context;
import android.service.notification.StatusBarNotification;

import com.parishod.watomagic.replyproviders.model.AttachmentInfo;
import com.parishod.watomagic.replyproviders.model.NotificationData;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.MediaType;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import okio.Timeout;

/**
 * Pruebas de las APIs de adjuntos expuestas a los bots. No realizan tráfico de red real:
 * el transporte HTTP se inyecta con {@link FakeCallFactory}.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class BotAndroidAPITest {

    private static final MediaType TEXT_PLAIN = MediaType.parse("text/plain");

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private BotAndroidAPI api;
    private AttachmentExtractor extractor;
    private FakeCallFactory callFactory;

    @Before
    public void setUp() {
        AttachmentPolicy.resetToDefaults();
        Context context = RuntimeEnvironment.getApplication();
        callFactory = new FakeCallFactory();
        api = new BotAndroidAPI(context, callFactory);
        extractor = mock(AttachmentExtractor.class);
    }

    @After
    public void tearDown() {
        AttachmentPolicy.resetToDefaults();
    }

    @Test
    public void getAttachmentInfo_returnsDocumentMetadata() throws Exception {
        AttachmentInfo document = documentAttachment("doc-1", null);
        api.setCurrentAttachments(Collections.singletonList(document));

        String raw = api.getAttachmentInfo(extractor, "doc-1");
        assertNotNull(raw);

        JSONObject json = new JSONObject(raw);
        assertEquals("doc-1", json.getString("id"));
        assertEquals("informe.pdf", json.getString("filename"));
        assertEquals("pdf", json.getString("extension"));
        assertEquals("DOCUMENT", json.getString("kind"));
        assertEquals("application/pdf", json.getString("mimeType"));
        assertEquals(2048L, json.getLong("size"));
        assertEquals("notification", json.getString("source"));
        assertFalse(json.getBoolean("hasFile"));
        assertFalse(json.getBoolean("hasThumbnail"));
        assertFalse(json.has("thumbnailBase64"));
    }

    @Test
    public void notificationAttachments_andAndroidAttachmentJson_shareSameShape() throws Exception {
        AttachmentInfo image = new AttachmentInfo("img-1", "image/jpeg", 1234L,
                AttachmentInfo.SourceType.URI, "/tmp/foto.jpg", "dGh1bWI=",
                "foto.jpg", "jpg", "IMAGE", "notification");
        api.setCurrentAttachments(Collections.singletonList(image));

        JSONObject apiInfo = new JSONObject(api.getAttachmentInfo(extractor, "img-1"));
        JSONObject listItem = new JSONArray(api.listAttachments(extractor)).getJSONObject(0);

        Notification notification = new Notification();
        notification.extras.putCharSequence("android.title", "Chat");
        StatusBarNotification sbn = mock(StatusBarNotification.class);
        when(sbn.getNotification()).thenReturn(notification);
        when(sbn.getPackageName()).thenReturn("com.whatsapp");
        NotificationData data = new NotificationData(sbn, null, null, "",
                Collections.singletonList(image), false);
        JSONObject mapped = new JSONObject(BotJsEngine.BotNotificationMapper.toJson(data))
                .getJSONArray("attachments").getJSONObject(0);

        assertSameJsonObject(mapped, apiInfo);
        assertSameJsonObject(mapped, listItem);
        assertEquals("IMAGE", mapped.getString("kind"));
        assertTrue(mapped.getBoolean("hasFile"));
        assertTrue(mapped.getBoolean("hasThumbnail"));
        assertEquals("dGh1bWI=", mapped.getString("thumbnailBase64"));
        assertEquals(10, mapped.length());
    }

    private static void assertSameJsonObject(JSONObject expected, JSONObject actual)
            throws Exception {
        assertEquals(expected.length(), actual.length());
        java.util.Iterator<String> keys = expected.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            assertTrue("missing key " + key, actual.has(key));
            Object expectedValue = expected.get(key);
            Object actualValue = actual.get(key);
            if (expectedValue instanceof Number) {
                assertEquals(((Number) expectedValue).longValue(),
                        ((Number) actualValue).longValue());
            } else {
                assertEquals(expectedValue, actualValue);
            }
        }
    }

    @Test
    public void getAttachmentInfo_unknownIdReturnsNull() {
        api.setCurrentAttachments(Collections.emptyList());
        assertNull(api.getAttachmentInfo(extractor, "missing"));
    }

    @Test
    public void listAttachments_returnsJsonArrayOfCurrentExecution() throws Exception {
        AttachmentInfo document = documentAttachment("doc-1", null);
        AttachmentInfo audio = new AttachmentInfo("aud-1", "audio/ogg", 1024,
                AttachmentInfo.SourceType.URI, null, null,
                "nota.ogg", "ogg", "AUDIO", "notification");
        api.setCurrentAttachments(java.util.Arrays.asList(document, audio));

        JSONArray array = new JSONArray(api.listAttachments(extractor));
        assertEquals(2, array.length());
        assertEquals("doc-1", array.getJSONObject(0).getString("id"));
        assertEquals("AUDIO", array.getJSONObject(1).getString("kind"));
    }

    @Test
    public void readAttachmentAsBase64_enforcesConfiguredLimit() throws Exception {
        File file = temporaryFolder.newFile("nota.txt");
        Files.write(file.toPath(), "contenido".getBytes(StandardCharsets.UTF_8));
        AttachmentInfo document = documentAttachment("txt-1", file.getAbsolutePath());
        api.setCurrentAttachments(Collections.singletonList(document));

        AttachmentPolicy.setMaxBase64Bytes(4L);
        assertNull(api.readAttachmentAsBase64(extractor, "txt-1"));

        AttachmentPolicy.setMaxBase64Bytes(1024L);
        String base64 = api.readAttachmentAsBase64(extractor, "txt-1");
        assertNotNull(base64);
        assertTrue(base64.length() > 0);
    }

    @Test
    public void uploadAttachment_rejectsNonHttpsUrl() throws Exception {
        api.setCurrentAttachments(Collections.singletonList(documentAttachment("doc-1", null)));

        String raw = api.uploadAttachment("http://example.com/upload", extractor,
                "doc-1", "file", null);
        JSONObject json = new JSONObject(raw);

        assertEquals(0, json.getInt("status"));
        assertTrue(json.has("error"));
    }

    @Test
    public void validateHttpsUrl_rejectsNonHttpsAndInternalHosts() {
        assertEquals("Only HTTPS URLs are allowed",
                BotAndroidAPI.validateHttpsUrl("http://example.com/upload"));
        assertNotNull(BotAndroidAPI.validateHttpsUrl("https://localhost/upload"));
        assertNotNull(BotAndroidAPI.validateHttpsUrl("https://api.localhost/upload"));
        assertNotNull(BotAndroidAPI.validateHttpsUrl("https://127.0.0.1/upload"));
        assertNotNull(BotAndroidAPI.validateHttpsUrl("https://127.10.20.30/upload"));
        assertNotNull(BotAndroidAPI.validateHttpsUrl("https://10.0.0.5/upload"));
        assertNotNull(BotAndroidAPI.validateHttpsUrl("https://172.16.4.4/upload"));
        assertNotNull(BotAndroidAPI.validateHttpsUrl("https://172.31.255.1/upload"));
        assertNotNull(BotAndroidAPI.validateHttpsUrl("https://192.168.1.10/upload"));
        assertNotNull(BotAndroidAPI.validateHttpsUrl("https://169.254.10.10/upload"));
        assertNotNull(BotAndroidAPI.validateHttpsUrl("https://[::1]/upload"));
        assertNotNull(BotAndroidAPI.validateHttpsUrl("https://[fd00::1]/upload"));
        assertNotNull(BotAndroidAPI.validateHttpsUrl("https://[fe80::1]/upload"));
        assertNotNull(BotAndroidAPI.validateHttpsUrl("https://2130706433/upload"));
        assertNotNull(BotAndroidAPI.validateHttpsUrl("not a url"));

        assertNull(BotAndroidAPI.validateHttpsUrl("https://example.com/upload"));
        assertNull(BotAndroidAPI.validateHttpsUrl("https://203.0.113.10/upload"));
    }

    @Test
    public void uploadAttachment_rejectsLoopbackHostBeforeTouchingNetwork() throws Exception {
        File file = temporaryFolder.newFile("informe.pdf");
        Files.write(file.toPath(), "pdf".getBytes(StandardCharsets.UTF_8));
        api.setCurrentAttachments(Collections.singletonList(
                documentAttachment("doc-1", file.getAbsolutePath())));

        JSONObject json = new JSONObject(api.uploadAttachment("https://127.0.0.1/upload",
                extractor, "doc-1", "file", null));

        assertEquals(0, json.getInt("status"));
        assertTrue(json.getString("error").contains("host is not allowed"));
        assertTrue(callFactory.requests().isEmpty());
    }

    @Test
    public void uploadAttachment_rejectsRedirectToHttp() throws Exception {
        File file = temporaryFolder.newFile("informe.pdf");
        Files.write(file.toPath(), "pdf".getBytes(StandardCharsets.UTF_8));
        api.setCurrentAttachments(Collections.singletonList(
                documentAttachment("doc-1", file.getAbsolutePath())));
        callFactory.enqueue(response(302, "Found", "Location", "http://example.com/upload"));

        JSONObject json = new JSONObject(api.uploadAttachment("https://example.com/upload",
                extractor, "doc-1", "file", null));

        assertEquals(0, json.getInt("status"));
        assertTrue(json.getString("error").contains("Redirect rejected"));
        assertEquals(1, callFactory.requests().size());
    }

    @Test
    public void uploadAttachment_rejectsRedirectToPrivateHost() throws Exception {
        File file = temporaryFolder.newFile("informe.pdf");
        Files.write(file.toPath(), "pdf".getBytes(StandardCharsets.UTF_8));
        api.setCurrentAttachments(Collections.singletonList(
                documentAttachment("doc-1", file.getAbsolutePath())));
        callFactory.enqueue(response(307, "Temporary Redirect", "Location", "https://10.0.0.1/upload"));

        JSONObject json = new JSONObject(api.uploadAttachment("https://example.com/upload",
                extractor, "doc-1", "file", null));

        assertEquals(0, json.getInt("status"));
        assertTrue(json.getString("error").contains("Redirect rejected"));
        assertEquals(1, callFactory.requests().size());
    }

    @Test
    public void uploadAttachment_followsHttpsRedirectAndSetsContentLength() throws Exception {
        File file = temporaryFolder.newFile("informe.pdf");
        byte[] payload = "contenido-del-pdf".getBytes(StandardCharsets.UTF_8);
        Files.write(file.toPath(), payload);
        api.setCurrentAttachments(Collections.singletonList(
                documentAttachment("doc-1", file.getAbsolutePath())));
        callFactory.enqueue(response(307, "Temporary Redirect", "Location", "https://cdn.example.com/upload"));
        callFactory.enqueue(response(201, "Created"));

        JSONObject json = new JSONObject(api.uploadAttachment("https://example.com/upload",
                extractor, "doc-1", "document", null));

        assertEquals(201, json.getInt("status"));
        assertEquals("ok", json.getString("body"));
        assertEquals(2, callFactory.requests().size());

        Request upload = callFactory.requests().get(1);
        assertEquals("https://cdn.example.com/upload", upload.url().toString());
        assertNotNull(upload.body());
        MediaType multipart = upload.body().contentType();
        assertNotNull(multipart);
        assertTrue(multipart.toString().startsWith("multipart/form-data; boundary="));

        byte[] sent = callFactory.uploadedBody();
        assertEquals(upload.body().contentLength(), sent.length);

        String sentText = new String(sent, StandardCharsets.UTF_8);
        assertTrue(sentText.contains("Content-Disposition: form-data; name=\"document\"; "
                + "filename=\"informe.pdf\"; filename*=UTF-8''informe.pdf"));
        assertTrue(sentText.contains("Content-Type: application/pdf"));
        assertTrue(sentText.contains("contenido-del-pdf"));
        assertTrue(sentText.trim().endsWith("--"));
    }

    @Test
    public void uploadAttachment_encodesNonAsciiFilenamePerRfc5987() throws Exception {
        File file = temporaryFolder.newFile("adjunto.bin");
        Files.write(file.toPath(), "datos".getBytes(StandardCharsets.UTF_8));
        AttachmentInfo attachment = new AttachmentInfo("doc-2", "application/pdf", 5L,
                AttachmentInfo.SourceType.URI, file.getAbsolutePath(), null,
                "informe año.pdf", "pdf", "DOCUMENT", "notification");
        api.setCurrentAttachments(Collections.singletonList(attachment));
        callFactory.enqueue(response(200, "OK"));

        JSONObject json = new JSONObject(api.uploadAttachment("https://example.com/upload",
                extractor, "doc-2", "document", null));
        assertEquals(200, json.getInt("status"));

        String sentText = new String(callFactory.uploadedBody(), StandardCharsets.UTF_8);
        assertTrue(sentText.contains("filename=\"informe a_o.pdf\""));
        assertTrue(sentText.contains("filename*=UTF-8''informe%20a%C3%B1o.pdf"));
    }

    @Test
    public void uploadAttachment_sanitizesInjectedContentType() throws Exception {
        File file = temporaryFolder.newFile("adjunto.bin");
        Files.write(file.toPath(), "datos".getBytes(StandardCharsets.UTF_8));
        AttachmentInfo attachment = new AttachmentInfo("doc-3", "text/plain\r\nX-Injected: yes", 5L,
                AttachmentInfo.SourceType.URI, file.getAbsolutePath(), null,
                "adjunto.bin", "bin", "DOCUMENT", "notification");
        api.setCurrentAttachments(Collections.singletonList(attachment));
        callFactory.enqueue(response(200, "OK"));

        JSONObject json = new JSONObject(api.uploadAttachment("https://example.com/upload",
                extractor, "doc-3", "document", null));
        assertEquals(200, json.getInt("status"));

        String sentText = new String(callFactory.uploadedBody(), StandardCharsets.UTF_8);
        assertTrue(sentText.contains("Content-Type: application/octet-stream"));
        assertFalse(sentText.contains("X-Injected"));
    }

    @Test
    public void sanitizeContentType_acceptsOnlyTypeSlashSubtype() {
        assertEquals("application/pdf", BotAndroidAPI.sanitizeContentType("application/pdf"));
        assertEquals("image/svg+xml", BotAndroidAPI.sanitizeContentType(" image/svg+xml "));
        assertEquals(AttachmentPolicy.MIME_OCTET_STREAM,
                BotAndroidAPI.sanitizeContentType("text/plain\r\nX-Injected: 1"));
        assertEquals(AttachmentPolicy.MIME_OCTET_STREAM,
                BotAndroidAPI.sanitizeContentType("text/plain; charset=utf-8"));
        assertEquals(AttachmentPolicy.MIME_OCTET_STREAM, BotAndroidAPI.sanitizeContentType(null));
        assertEquals(AttachmentPolicy.MIME_OCTET_STREAM, BotAndroidAPI.sanitizeContentType("nonsense"));
    }

    @Test
    public void uploadAttachment_rejectsResponseLargerThanOneMegabyte() throws Exception {
        File file = temporaryFolder.newFile("informe.pdf");
        Files.write(file.toPath(), "pdf".getBytes(StandardCharsets.UTF_8));
        api.setCurrentAttachments(Collections.singletonList(
                documentAttachment("doc-1", file.getAbsolutePath())));
        callFactory.enqueue(response(200, "OK", null, null, new byte[1024 * 1024 + 1]));

        JSONObject json = new JSONObject(api.uploadAttachment("https://example.com/upload",
                extractor, "doc-1", "file", null));

        assertEquals(0, json.getInt("status"));
        assertTrue(json.getString("error").contains("1 MB limit"));
    }

    @Test
    public void httpRequest_rejectsResponseLargerThanOneMegabyte() throws Exception {
        callFactory.enqueue(response(200, "OK", null, null, new byte[1024 * 1024 + 1]));

        try {
            api.httpRequest("{\"url\":\"https://example.com/data\"}");
            fail("expected IOException");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("1 MB limit"));
        }
        assertTrue(callFactory.lastRequestWasClosed());
    }

    @Test
    public void httpRequest_rejectsPrivateHost() {
        try {
            api.httpRequest("{\"url\":\"https://192.168.0.1/data\"}");
            fail("expected IOException");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("host is not allowed"));
        }
        assertTrue(callFactory.requests().isEmpty());
    }

    @Test
    public void uploadAttachment_doesNotResolveForeignAttachmentIds() throws Exception {
        File cached = temporaryFolder.newFile("viejo.pdf");
        Files.write(cached.toPath(), "viejo".getBytes(StandardCharsets.UTF_8));
        when(extractor.getAttachmentPath("viejo")).thenReturn(cached.getAbsolutePath());
        api.setCurrentAttachments(Collections.emptyList());

        JSONObject json = new JSONObject(api.uploadAttachment("https://example.com/upload",
                extractor, "viejo", "file", null));

        assertEquals(0, json.getInt("status"));
        assertTrue(json.getString("error").contains("not found"));
        verify(extractor, never()).getAttachmentPath(anyString());
        assertNull(api.getAttachmentPath(extractor, "viejo"));
        assertTrue(callFactory.requests().isEmpty());
    }

    @Test
    public void parseKind_rejectsVideoAndOther() {
        try {
            BotAndroidAPI.parseKind("VIDEO");
            fail("VIDEO must be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("VIDEO"));
        }
        try {
            BotAndroidAPI.parseKind("OTHER");
            fail("OTHER must be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("OTHER"));
        }
        try {
            BotAndroidAPI.parseKind("sticker");
            fail("unknown kinds must be rejected");
        } catch (IllegalArgumentException expected) {
            // expected
        }
        assertEquals(AttachmentPolicy.Kind.IMAGE, BotAndroidAPI.parseKind(null));
        assertEquals(AttachmentPolicy.Kind.IMAGE, BotAndroidAPI.parseKind("  "));
        assertEquals(AttachmentPolicy.Kind.DOCUMENT, BotAndroidAPI.parseKind("document"));
        assertEquals(AttachmentPolicy.Kind.AUDIO, BotAndroidAPI.parseKind("Audio"));
    }

    @Test
    public void readAttachmentAsBase64_capsTransportAt20Mb() throws Exception {
        File big = temporaryFolder.newFile("enorme.bin");
        try (RandomAccessFile raf = new RandomAccessFile(big, "rw")) {
            raf.setLength(21L * 1024L * 1024L);
        }
        AttachmentInfo attachment = new AttachmentInfo("big-1", "application/octet-stream", big.length(),
                AttachmentInfo.SourceType.URI, big.getAbsolutePath(), null,
                "enorme.bin", "bin", "DOCUMENT", "notification");
        api.setCurrentAttachments(Collections.singletonList(attachment));
        // Aunque el usuario configure 100 MB, el transporte no pasa de 20 MB.
        AttachmentPolicy.setMaxBase64Bytes(100L * AttachmentPolicy.MB);

        assertNull(api.readAttachmentAsBase64(extractor, "big-1"));
    }

    private static AttachmentInfo documentAttachment(String id, String path) {
        return new AttachmentInfo(id, "application/pdf", 2048L,
                AttachmentInfo.SourceType.URI, path, null,
                "informe.pdf", "pdf", "DOCUMENT", "notification");
    }

    private static Response response(int code, String message) {
        return response(code, message, null, null, "ok".getBytes(StandardCharsets.UTF_8));
    }

    private static Response response(int code, String message, String headerName, String headerValue) {
        return response(code, message, headerName, headerValue, "ok".getBytes(StandardCharsets.UTF_8));
    }

    private static Response response(int code, String message, String headerName,
                                     String headerValue, byte[] body) {
        Response.Builder builder = new Response.Builder()
                .request(new Request.Builder().url("https://example.com/upload").build())
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message(message)
                .body(ResponseBody.create(TEXT_PLAIN, body));
        if (headerName != null) {
            builder.header(headerName, headerValue);
        }
        return builder.build();
    }

    /**
     * Transporte falso: guarda la petición, escribe el cuerpo multipart en un buffer y
     * devuelve las respuestas encoladas en orden.
     */
    private static final class FakeCallFactory implements Call.Factory {

        private final List<Request> requests = new ArrayList<>();
        private final List<Response> responses = new ArrayList<>();
        private final ByteArrayOutputStream uploaded = new ByteArrayOutputStream();
        private boolean lastResponseClosed;

        void enqueue(Response response) {
            responses.add(response);
        }

        List<Request> requests() {
            return requests;
        }

        byte[] uploadedBody() {
            return uploaded.toByteArray();
        }

        boolean lastRequestWasClosed() {
            return lastResponseClosed;
        }

        @Override
        public Call newCall(Request request) {
            requests.add(request);
            Response template = responses.isEmpty() ? null : responses.remove(0);
            Response response = template != null
                    ? template.newBuilder().request(request).build()
                    : null;
            return new FakeCall(request, response);
        }

        private final class FakeCall implements Call {

            private final Request request;
            private final Response response;
            private boolean executed;

            FakeCall(Request request, Response response) {
                this.request = request;
                this.response = response;
            }

            @Override
            public Request request() {
                return request;
            }

            @Override
            public Response execute() throws IOException {
                if (response == null) {
                    throw new IOException("No response queued in FakeCallFactory");
                }
                executed = true;
                uploaded.reset();
                if (request.body() != null) {
                    Buffer buffer = new Buffer();
                    request.body().writeTo(buffer);
                    uploaded.write(buffer.readByteArray());
                }
                lastResponseClosed = false;
                return new Response.Builder()
                        .request(response.request())
                        .protocol(response.protocol())
                        .code(response.code())
                        .message(response.message())
                        .headers(response.headers())
                        .body(new TrackingResponseBody(response.body(), this))
                        .build();
            }

            @Override
            public void enqueue(Callback responseCallback) {
                throw new UnsupportedOperationException("Synchronous transport only");
            }

            @Override
            public void cancel() {
                // no-op
            }

            @Override
            public boolean isExecuted() {
                return executed;
            }

            @Override
            public boolean isCanceled() {
                return false;
            }

            @Override
            public Timeout timeout() {
                return Timeout.NONE;
            }

            @Override
            public Call clone() {
                return new FakeCall(request, response);
            }

            void markClosed() {
                lastResponseClosed = true;
            }
        }

        /** ResponseBody que avisa cuando el cliente lo cierra. */
        private static final class TrackingResponseBody extends ResponseBody {

            private final ResponseBody delegate;
            private final FakeCall call;

            TrackingResponseBody(ResponseBody delegate, FakeCall call) {
                this.delegate = delegate;
                this.call = call;
            }

            @Override
            public MediaType contentType() {
                return delegate.contentType();
            }

            @Override
            public long contentLength() {
                return delegate.contentLength();
            }

            @Override
            public okio.BufferedSource source() {
                return delegate.source();
            }

            @Override
            public void close() {
                call.markClosed();
                delegate.close();
            }
        }
    }
}
