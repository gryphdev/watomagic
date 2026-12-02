package com.parishod.watomagic.botjs;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.util.Base64;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import com.parishod.watomagic.replyproviders.model.AttachmentInfo;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.BufferedSink;

/**
 * Exposición controlada de funcionalidades Android hacia los bots.
 *
 * <p>El transporte HTTP es síncrono (bloquea el hilo del bot) y usa estos timeouts
 * reales del cliente: conexión 10 s, lectura 30 s y escritura 15 s. No hay ningún
 * timeout configurable desde el script. Las redirecciones no se
 * siguen de forma automática: cada {@code Location} se abre en un salto nuevo y se
 * vuelve a validar (solo HTTPS y solo hosts públicos), con un máximo de
 * {@value #MAX_REDIRECTS} saltos.</p>
 */
public class BotAndroidAPI {

    private static final String TAG = "BotAndroidAPI";
    private static final String STORAGE_NAME = "bot_storage";
    private static final MediaType DEFAULT_MEDIA_TYPE = MediaType.parse("application/json; charset=utf-8");
    private static final String DEFAULT_FIELD_NAME = "file";
    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int READ_TIMEOUT_MS = 30_000;
    private static final int WRITE_TIMEOUT_MS = 15_000;
    private static final int UPLOAD_BUFFER_SIZE = 8192;

    /** Tope duro del cuerpo de respuesta, tanto de {@code httpRequest} como de {@code uploadAttachment}. */
    private static final int MAX_RESPONSE_BYTES = 1024 * 1024;
    /** Saltos de redirección que se aceptan tras revalidar cada {@code Location}. */
    private static final int MAX_REDIRECTS = 3;
    /** Techo del transporte Base64, además del límite configurable por el usuario. */
    private static final long MAX_BASE64_TRANSPORT_BYTES = 20L * AttachmentPolicy.MB;

    private static final Pattern CONTENT_TYPE_PATTERN =
            Pattern.compile("^[\\w.+-]+/[\\w.+-]+$");
    private static final Pattern HEADER_NAME_PATTERN =
            Pattern.compile("^[!#$%&'*+.^_`|~0-9A-Za-z-]+$");
    private static final Pattern IPV4_LITERAL_PATTERN =
            Pattern.compile("^\\d{1,10}(\\.\\d{1,3}){0,3}$");
    private static final char[] HEX = "0123456789ABCDEF".toCharArray();

    private final Context context;
    private final SharedPreferences botStorage;
    private final Call.Factory callFactory;
    private List<AttachmentInfo> currentAttachments = Collections.emptyList();

    public BotAndroidAPI(@NonNull Context context) {
        this(context, createHttpClient());
    }

    /**
     * Constructor con transporte inyectable. Solo para tests: evita tráfico de red real.
     */
    @VisibleForTesting
    BotAndroidAPI(@NonNull Context context, @NonNull Call.Factory callFactory) {
        this.context = context.getApplicationContext();
        this.botStorage = this.context.getSharedPreferences(STORAGE_NAME, Context.MODE_PRIVATE);
        this.callFactory = callFactory;
    }

    @NonNull
    private static OkHttpClient createHttpClient() {
        // Los redirects se siguen a mano para poder revalidar cada Location antes de
        // abrir la conexión: un 301/302 nunca puede degradar a http:// ni a una IP privada.
        return new OkHttpClient.Builder()
                .connectTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .readTimeout(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .writeTimeout(WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
                .build();
    }

    // Logging
    public void log(String level, String message) {
        // Log a Logcat (siempre)
        switch (level) {
            case "error":
                Log.e(TAG, message);
                break;
            case "warn":
                Log.w(TAG, message);
                break;
            case "info":
                Log.i(TAG, message);
                break;
            default:
                Log.d(TAG, message);
                break;
        }

        // Capturar en BotLogCapture si el modo debug está habilitado
        BotLogCapture.addLog(level, message);
    }

    // Storage
    @Nullable
    public String storageGet(String key) {
        return botStorage.getString(key, null);
    }

    public void storageSet(String key, String value) {
        botStorage.edit().putString(key, value).apply();
    }

    public void storageRemove(String key) {
        botStorage.edit().remove(key).apply();
    }

    public String[] storageKeys() {
        Map<String, ?> all = botStorage.getAll();
        return all.keySet().toArray(new String[0]);
    }

    // HTTP

    /**
     * Ejecuta una petición HTTP síncrona y devuelve el cuerpo de la respuesta como texto.
     *
     * <p>La URL debe ser {@code https} y apuntar a un host público (se rechazan
     * loopback, redes privadas, link-local y multicast). Los redirects se siguen a mano
     * hasta {@value #MAX_REDIRECTS} saltos revalidando cada {@code Location}; como en
     * cualquier cliente HTTP estándar, un 301/302/303 tras POST/PUT/DELETE pasa a GET y
     * un 307/308 conserva método y cuerpo. La respuesta se cierra siempre y su cuerpo
     * está limitado a 1 MB.</p>
     *
     * @throws IOException si la URL no es válida, la respuesta no es 2xx, el cuerpo
     *                     excede el tope o falla la red
     */
    public String httpRequest(String optionsJson) throws IOException {
        try {
            JSONObject options = new JSONObject(optionsJson);
            String url = options.getString("url");
            String urlError = validateHttpsUrl(url);
            if (urlError != null) {
                throw new IOException(urlError);
            }

            String method = options.optString("method", "GET").toUpperCase(Locale.US);
            JSONObject headersObj = options.optJSONObject("headers");
            String bodyString = options.optString("body", null);
            MediaType mediaType = extractMediaType(headersObj);

            String currentUrl = url;
            String currentMethod = method;
            String currentBody = bodyString;
            for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
                Request.Builder builder = new Request.Builder().url(currentUrl);
                addRequestHeaders(builder, headersObj);
                switch (currentMethod) {
                    case "POST":
                    case "PUT":
                        RequestBody requestBody = RequestBody.create(
                                currentBody != null ? currentBody : "",
                                mediaType
                        );
                        builder.method(currentMethod, requestBody);
                        break;
                    case "DELETE":
                        builder.delete();
                        break;
                    default:
                        builder.get();
                        break;
                }

                // try-with-resources cierra la Response en éxito, en error y en redirect.
                try (Response response = callFactory.newCall(builder.build()).execute()) {
                    int status = response.code();
                    if (isRedirect(status)) {
                        currentUrl = resolveRedirect(currentUrl, response);
                        if (status != 307 && status != 308
                                && !"GET".equals(currentMethod)
                                && !"HEAD".equals(currentMethod)) {
                            // Comportamiento estándar (RFC 9110 §15.4): 301/302/303 degradan a GET.
                            currentMethod = "GET";
                            currentBody = null;
                        }
                        continue;
                    }
                    if (!response.isSuccessful()) {
                        throw new IOException("HTTP " + status + ": " + response.message());
                    }
                    return readResponseBody(response.body());
                }
            }
            throw new IOException("Too many redirects (max " + MAX_REDIRECTS + ")");
        } catch (JSONException e) {
            throw new IOException("Invalid options JSON", e);
        }
    }

    @NonNull
    private static MediaType extractMediaType(@Nullable JSONObject headers) {
        if (headers == null) return DEFAULT_MEDIA_TYPE;
        String contentType = headers.optString("Content-Type", null);
        if (contentType == null) {
            return DEFAULT_MEDIA_TYPE;
        }
        MediaType mediaType = MediaType.parse(contentType);
        return mediaType != null ? mediaType : DEFAULT_MEDIA_TYPE;
    }

    private static void addRequestHeaders(@NonNull Request.Builder builder,
                                          @Nullable JSONObject headers) throws IOException {
        if (headers == null) {
            return;
        }
        Iterator<String> keys = headers.keys();
        while (keys.hasNext()) {
            String name = keys.next();
            String value = headers.optString(name, null);
            if (value == null) {
                continue;
            }
            if (!isValidHeader(name, value)) {
                throw new IOException("Invalid HTTP header: " + name);
            }
            builder.addHeader(name, value);
        }
    }

    // Utils
    public long getCurrentTime() {
        return System.currentTimeMillis();
    }

    public String getAppName(String packageName) {
        PackageManager pm = context.getPackageManager();
        try {
            ApplicationInfo appInfo = pm.getApplicationInfo(packageName, 0);
            CharSequence label = pm.getApplicationLabel(appInfo);
            return label != null ? label.toString() : packageName;
        } catch (PackageManager.NameNotFoundException e) {
            return packageName;
        }
    }

    // Attachment access - these methods are called with attachment context from BotJsEngine

    /**
     * Sets the attachments of the current bot execution so the JSON helpers can resolve
     * metadata by id without exposing the extractor internals.
     */
    public void setCurrentAttachments(@Nullable List<AttachmentInfo> attachments) {
        this.currentAttachments = attachments != null ? attachments : Collections.emptyList();
    }

    @Nullable
    private AttachmentInfo findAttachment(@Nullable String attachmentId) {
        if (attachmentId == null) {
            return null;
        }
        for (AttachmentInfo attachment : currentAttachments) {
            if (attachmentId.equals(attachment.getId())) {
                return attachment;
            }
        }
        return null;
    }

    /**
     * Returns the absolute path of an attachment of the <em>current</em> notification.
     *
     * <p>Ids that are not part of the current execution are rejected: the extractor cache
     * is persistent, so falling back to it would let a bot read attachments from previous
     * notifications.</p>
     */
    @Nullable
    public String getAttachmentPath(@NonNull AttachmentExtractor extractor, @NonNull String attachmentId) {
        try {
            AttachmentInfo attachment = findAttachment(attachmentId);
            if (attachment == null) {
                Log.w(TAG, "Attachment " + attachmentId + " does not belong to this notification");
                return null;
            }
            String knownPath = attachment.getTemporaryPath();
            if (knownPath != null && new File(knownPath).isFile()) {
                return knownPath;
            }
            String path = extractor.getAttachmentPath(attachmentId);
            return path != null && new File(path).isFile() ? path : null;
        } catch (Exception e) {
            Log.e(TAG, "Error getting attachment path", e);
            return null;
        }
    }

    /**
     * Returns the metadata of one attachment as JSON, or {@code null} when it is unknown.
     */
    @Nullable
    public String getAttachmentInfo(@NonNull AttachmentExtractor extractor, @NonNull String attachmentId) {
        try {
            AttachmentInfo attachment = findAttachment(attachmentId);
            if (attachment == null) {
                return null;
            }
            return attachmentToJson(attachment).toString();
        } catch (Exception e) {
            Log.e(TAG, "Error serializing attachment info", e);
            return null;
        }
    }

    /**
     * Returns every attachment of the current execution as a JSON array.
     */
    @NonNull
    public String listAttachments(@NonNull AttachmentExtractor extractor) {
        JSONArray array = new JSONArray();
        for (AttachmentInfo attachment : currentAttachments) {
            try {
                array.put(attachmentToJson(attachment));
            } catch (JSONException e) {
                Log.w(TAG, "Could not serialize attachment " + attachment.getId());
            }
        }
        return array.toString();
    }

    @NonNull
    private JSONObject attachmentToJson(@NonNull AttachmentInfo attachment) throws JSONException {
        JSONObject json = new JSONObject();
        json.put("id", attachment.getId());
        putNullable(json, "filename", attachment.getFilename());
        putNullable(json, "extension", attachment.getExtension());
        putNullable(json, "kind", attachment.getKind());
        json.put("mimeType", attachment.getMimeType());
        json.put("size", attachment.getSize());
        json.put("hasFile", attachment.hasFile());
        putNullable(json, "source", attachment.getSource());
        json.put("hasThumbnail", attachment.getThumbnailBase64() != null);
        return json;
    }

    private static void putNullable(@NonNull JSONObject json, @NonNull String key,
                                    @Nullable String value) throws JSONException {
        json.put(key, value != null ? value : JSONObject.NULL);
    }

    /**
     * Returns the cached WhatsApp storage discovery index without document ids.
     */
    @NonNull
    public String getWhatsAppStorageInfo(@NonNull Context context) {
        JSONObject json = new JSONObject();
        try {
            WhatsAppStorageDiscovery.DiscoveryResult result =
                    WhatsAppStorageDiscovery.loadCached(context);
            if (result == null) {
                json.put("valid", false);
                json.put("profile", JSONObject.NULL);
                json.put("folders", new JSONArray());
                json.put("reason", "not_indexed");
                return json.toString();
            }

            json.put("valid", result.valid);
            json.put("profile", result.profile != null ? result.profile : JSONObject.NULL);
            JSONArray folders = new JSONArray();
            for (Map.Entry<String, WhatsAppStorageDiscovery.FolderRef> entry
                    : result.getFolders().entrySet()) {
                JSONObject folder = new JSONObject();
                folder.put("kind", entry.getKey());
                folder.put("name", entry.getValue().displayName);
                folders.put(folder);
            }
            json.put("folders", folders);
            json.put("reason", result.reason != null ? result.reason : JSONObject.NULL);
            return json.toString();
        } catch (Exception e) {
            Log.e(TAG, "Error building WhatsApp storage info", e);
            try {
                json.put("valid", false);
                json.put("profile", JSONObject.NULL);
                json.put("folders", new JSONArray());
                json.put("reason", "unavailable");
            } catch (JSONException ignored) {
                // Literal keys only; this cannot happen.
            }
            return json.toString();
        }
    }

    public boolean validateWhatsAppMediaAccess(@NonNull WhatsAppMediaResolver resolver) {
        try {
            return resolver.hasMediaFolderAccess();
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Resolves and reads the newest WhatsApp media of the requested kind as raw Base64.
     * A missing filter defaults to images for backwards compatibility.
     */
    @Nullable
    public String readLatestWhatsAppMedia(@NonNull WhatsAppMediaResolver resolver, long timestamp,
                                          @Nullable String kindFilter) {
        try {
            AttachmentPolicy.Kind kind = parseKind(kindFilter);
            if (kind == null) {
                return null;
            }
            long maxBytes = AttachmentPolicy.getMaxBytes(kind);
            if (maxBytes <= 0L) {
                return null;
            }
            WhatsAppMediaResolver.ResolvedMedia media = resolver.resolveLatest(timestamp, kind);
            if (media == null) {
                return null;
            }
            return resolver.readFileAsBase64(media.uri, maxBytes);
        } catch (Exception e) {
            Log.e(TAG, "Error reading WhatsApp media", e);
            return null;
        }
    }

    /**
     * Returns metadata of the newest WhatsApp media of the requested kind as JSON.
     */
    @Nullable
    public String readLatestWhatsAppMediaInfo(@NonNull WhatsAppMediaResolver resolver, long timestamp,
                                              @Nullable String kindFilter) {
        try {
            AttachmentPolicy.Kind kind = parseKind(kindFilter);
            if (kind == null) {
                return null;
            }
            WhatsAppMediaResolver.ResolvedMedia media = resolver.resolveLatest(timestamp, kind);
            if (media == null) {
                return null;
            }
            JSONObject json = new JSONObject();
            putNullable(json, "displayName", media.displayName);
            json.put("mime", media.mime);
            json.put("size", media.size);
            json.put("lastModified", media.lastModified);
            json.put("confidence", media.confidence);
            return json.toString();
        } catch (Exception e) {
            Log.e(TAG, "Error reading WhatsApp media info", e);
            return null;
        }
    }

    /**
     * Translates the kind filter exposed to bots. Only {@code IMAGE}, {@code DOCUMENT}
     * and {@code AUDIO} are accepted: {@code VIDEO} and {@code OTHER} are rejected
     * explicitly. A missing filter still defaults to {@code IMAGE}.
     *
     * @throws IllegalArgumentException when the kind is not accepted
     */
    @VisibleForTesting
    @Nullable
    static AttachmentPolicy.Kind parseKind(@Nullable String kindFilter) {
        if (kindFilter == null || kindFilter.trim().isEmpty()) {
            return AttachmentPolicy.Kind.IMAGE;
        }
        AttachmentPolicy.Kind kind;
        try {
            kind = AttachmentPolicy.Kind.valueOf(kindFilter.trim().toUpperCase(Locale.US));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Unsupported attachment kind: " + kindFilter, e);
        }
        if (kind == AttachmentPolicy.Kind.OTHER || kind == AttachmentPolicy.Kind.VIDEO) {
            throw new IllegalArgumentException("Unsupported attachment kind: " + kindFilter);
        }
        return kind;
    }

    /**
     * Uploads an attachment as {@code multipart/form-data} without buffering the file.
     * Returns a JSON object with the HTTP status and response body, or an error payload.
     *
     * <p>Las redirecciones se siguen a mano ({@value #MAX_REDIRECTS} saltos como máximo)
     * revalidando cada {@code Location}: un 301/302 nunca convierte el POST en GET ni
     * degrada a {@code http://}; el archivo se reenvía completo a la nueva URL. El
     * {@code Content-Length} se fija al tamaño realmente leído del archivo: si el archivo
     * cambia durante el envío, la subida falla en vez de truncar el cuerpo.</p>
     */
    @NonNull
    public String uploadAttachment(@NonNull String url, @NonNull AttachmentExtractor extractor,
                                   @Nullable String attachmentId, @Nullable String fieldName,
                                   @Nullable String headersJson) {
        JSONObject result = new JSONObject();
        try {
            String urlError = validateHttpsUrl(url);
            if (urlError != null) {
                return errorResult(result, urlError);
            }
            if (attachmentId == null || attachmentId.trim().isEmpty()) {
                return errorResult(result, "Attachment id is required");
            }

            File file = resolveAttachmentFile(extractor, attachmentId);
            if (file == null || !file.isFile() || !file.exists()) {
                return errorResult(result, "Attachment file not found");
            }

            AttachmentInfo attachment = findAttachment(attachmentId);
            AttachmentPolicy.Kind kind = resolveKind(attachment, file);
            long maxBytes = AttachmentPolicy.getMaxBytes(kind);
            if (maxBytes <= 0L || file.length() > maxBytes) {
                return errorResult(result, "Attachment exceeds the configured limit");
            }

            String safeFilename = AttachmentPolicy.sanitizeFilename(
                    attachment != null && attachment.getFilename() != null
                            ? attachment.getFilename() : file.getName(),
                    AttachmentPolicy.extensionForFilename(file.getName()));
            String mime = attachment != null ? attachment.getMimeType() : null;
            String contentType = sanitizeContentType(
                    AttachmentPolicy.resolveMime(mime, safeFilename));
            String field = sanitizeFieldName(fieldName);

            String boundary = "----WatomagicBoundary" + UUID.randomUUID().toString().replace("-", "");
            byte[] header = buildMultipartHeader(boundary, field, safeFilename, contentType);
            byte[] trailer = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
            MediaType multipartType = MediaType.parse("multipart/form-data; boundary=" + boundary);
            if (multipartType == null) {
                return errorResult(result, "Could not build the multipart request");
            }

            MultipartRequestBody body = new MultipartRequestBody(multipartType, header, file, trailer);
            String currentUrl = url;
            for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
                Request.Builder requestBuilder = new Request.Builder()
                        .url(currentUrl)
                        .post(body);
                applyExtraHeaders(requestBuilder, headersJson);
                Request request = requestBuilder.build();

                try (Response response = callFactory.newCall(request).execute()) {
                    int status = response.code();
                    if (isRedirect(status)) {
                        currentUrl = resolveRedirect(currentUrl, response);
                        continue;
                    }
                    result.put("status", status);
                    result.put("body", readResponseBody(response.body()));
                    return result.toString();
                }
            }
            return errorResult(result, "Too many redirects (max " + MAX_REDIRECTS + ")");
        } catch (Exception e) {
            Log.e(TAG, "Error uploading attachment", e);
            return errorResult(result,
                    e.getMessage() != null ? e.getMessage() : "Upload failed");
        }
    }

    @NonNull
    private static String errorResult(@NonNull JSONObject result, @NonNull String error) {
        try {
            result.put("status", 0);
            result.put("error", error);
        } catch (JSONException ignored) {
            // Literal keys only; this cannot happen.
        }
        return result.toString();
    }

    /**
     * Resolves the local file of an attachment of the current notification only.
     * Never falls back to the persistent extractor cache, so a bot cannot read
     * attachments that belonged to previous notifications.
     */
    @Nullable
    private File resolveAttachmentFile(@NonNull AttachmentExtractor extractor,
                                       @Nullable String attachmentId) {
        AttachmentInfo attachment = findAttachment(attachmentId);
        if (attachment == null) {
            return null;
        }
        String temporaryPath = attachment.getTemporaryPath();
        if (temporaryPath != null) {
            File file = new File(temporaryPath);
            if (file.isFile()) {
                return file;
            }
        }
        String path = extractor.getAttachmentPath(attachmentId);
        if (path == null) {
            return null;
        }
        File cached = new File(path);
        return cached.isFile() ? cached : null;
    }

    @NonNull
    private static AttachmentPolicy.Kind resolveKind(@Nullable AttachmentInfo attachment,
                                                     @NonNull File file) {
        if (attachment != null && attachment.getKind() != null) {
            try {
                return AttachmentPolicy.Kind.valueOf(attachment.getKind().toUpperCase(Locale.US));
            } catch (IllegalArgumentException ignored) {
                // Fall back to MIME/extension classification below.
            }
        }
        String mime = attachment != null ? attachment.getMimeType() : null;
        String name = attachment != null && attachment.getFilename() != null
                ? attachment.getFilename() : file.getName();
        return AttachmentPolicy.kindForMime(mime, name);
    }

    @NonNull
    private static String sanitizeFieldName(@Nullable String fieldName) {
        if (fieldName == null) {
            return DEFAULT_FIELD_NAME;
        }
        String cleaned = fieldName.replace("\"", "").replace("\r", "").replace("\n", "").trim();
        return cleaned.isEmpty() ? DEFAULT_FIELD_NAME : cleaned;
    }

    /**
     * Accepts a {@code Content-Type} only when it looks like {@code type/subtype} without
     * parameters or control characters. Anything else (e.g. a value carrying {@code \r\n})
     * degrades to {@code application/octet-stream} so it can never inject headers into the
     * multipart part.
     */
    @VisibleForTesting
    @NonNull
    static String sanitizeContentType(@Nullable String contentType) {
        if (contentType != null) {
            String trimmed = contentType.trim();
            if (CONTENT_TYPE_PATTERN.matcher(trimmed).matches()) {
                return trimmed;
            }
            Log.w(TAG, "Rejected invalid attachment Content-Type");
        }
        return AttachmentPolicy.MIME_OCTET_STREAM;
    }

    @NonNull
    private static byte[] buildMultipartHeader(@NonNull String boundary, @NonNull String field,
                                               @NonNull String filename, @NonNull String contentType) {
        String disposition = "form-data; name=\"" + escapeQuoted(field)
                + "\"; filename=\"" + escapeQuoted(toAsciiFallback(filename))
                + "\"; filename*=UTF-8''" + encodeRfc5987(filename);
        String header = "--" + boundary + "\r\n"
                + "Content-Disposition: " + disposition + "\r\n"
                + "Content-Type: " + contentType + "\r\n\r\n";
        return header.getBytes(StandardCharsets.UTF_8);
    }

    /** ASCII-only fallback for clients that ignore {@code filename*} (RFC 6266). */
    @NonNull
    private static String toAsciiFallback(@NonNull String value) {
        StringBuilder builder = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            builder.append(c >= 0x20 && c <= 0x7E ? c : '_');
        }
        return builder.toString();
    }

    @NonNull
    private static String escapeQuoted(@NonNull String value) {
        StringBuilder builder = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\\' || c == '"') {
                builder.append('\\');
            }
            if (c >= 0x20) {
                builder.append(c);
            }
        }
        return builder.toString();
    }

    /** Percent-encodes the UTF-8 bytes following RFC 5987 {@code attr-char}. */
    @NonNull
    private static String encodeRfc5987(@NonNull String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        StringBuilder builder = new StringBuilder(bytes.length * 3);
        for (byte raw : bytes) {
            int c = raw & 0xFF;
            boolean attrChar = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '!' || c == '#' || c == '$' || c == '&' || c == '+'
                    || c == '-' || c == '.' || c == '^' || c == '_' || c == '`'
                    || c == '|' || c == '~';
            if (attrChar) {
                builder.append((char) c);
            } else {
                builder.append('%').append(HEX[(c >> 4) & 0xF]).append(HEX[c & 0xF]);
            }
        }
        return builder.toString();
    }

    private static void applyExtraHeaders(@NonNull Request.Builder builder,
                                          @Nullable String headersJson) {
        if (headersJson == null || headersJson.trim().isEmpty()) {
            return;
        }
        try {
            JSONObject headers = new JSONObject(headersJson);
            Iterator<String> keys = headers.keys();
            while (keys.hasNext()) {
                String name = keys.next();
                String value = headers.optString(name, null);
                if (name == null || value == null || isReservedHeader(name)) {
                    continue;
                }
                if (!isValidHeader(name, value)) {
                    Log.w(TAG, "Ignoring invalid multipart header: " + name);
                    continue;
                }
                builder.addHeader(name, value);
            }
        } catch (JSONException e) {
            Log.w(TAG, "Ignoring invalid multipart headers JSON");
        }
    }

    private static boolean isReservedHeader(@NonNull String name) {
        return "Content-Type".equalsIgnoreCase(name)
                || "Content-Length".equalsIgnoreCase(name)
                || "Host".equalsIgnoreCase(name);
    }

    private static boolean isValidHeader(@NonNull String name, @NonNull String value) {
        if (!HEADER_NAME_PATTERN.matcher(name).matches()) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\r' || c == '\n' || c == 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * Reads at most {@value #MAX_RESPONSE_BYTES} bytes and closes the body.
     */
    @NonNull
    private static String readResponseBody(@Nullable ResponseBody body) throws IOException {
        if (body == null) {
            return "";
        }
        try (InputStream input = body.byteStream()) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[UPLOAD_BUFFER_SIZE];
            int total = 0;
            int read;
            while ((read = input.read(buffer)) != -1) {
                total += read;
                if (total > MAX_RESPONSE_BYTES) {
                    throw new IOException("Response exceeds the "
                            + (MAX_RESPONSE_BYTES / (1024 * 1024)) + " MB limit");
                }
                output.write(buffer, 0, read);
            }
            return output.toString("UTF-8");
        }
    }

    private static boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    /**
     * Resolves and revalidates the {@code Location} of a redirect. Throws when the target
     * is missing, unparseable or not an allowed HTTPS public URL.
     */
    @NonNull
    private static String resolveRedirect(@NonNull String currentUrl,
                                          @NonNull Response response) throws IOException {
        String location = response.header("Location");
        if (location == null || location.trim().isEmpty()) {
            throw new IOException("HTTP " + response.code() + " redirect without Location");
        }
        HttpUrl base = HttpUrl.parse(currentUrl);
        if (base == null) {
            throw new IOException("Invalid URL: " + currentUrl);
        }
        HttpUrl next = base.resolve(location.trim());
        if (next == null) {
            throw new IOException("Invalid redirect location");
        }
        String nextUrl = next.toString();
        String error = validateHttpsUrl(nextUrl);
        if (error != null) {
            throw new IOException("Redirect rejected: " + error);
        }
        return nextUrl;
    }

    /**
     * Validates an outbound URL: it must parse, use HTTPS and point to a public host.
     *
     * @return {@code null} when the URL is acceptable, otherwise the reason
     */
    @VisibleForTesting
    @Nullable
    static String validateHttpsUrl(@Nullable String url) {
        if (url == null || url.trim().isEmpty()) {
            return "URL is required";
        }
        // HttpUrl (not URI) canonicalizes numeric hosts such as 2130706433 to 127.0.0.1.
        HttpUrl parsed = HttpUrl.parse(url.trim());
        if (parsed == null) {
            return "Invalid URL";
        }
        if (!"https".equals(parsed.scheme())) {
            return "Only HTTPS URLs are allowed";
        }
        if (!isAllowedHost(parsed.host())) {
            return "URL host is not allowed";
        }
        return null;
    }

    /**
     * Rejects loopback, private, link-local, CGNAT and multicast targets. Numeric hosts
     * (including the decimal form {@code 2130706433}) are resolved as literals without DNS;
     * host names are left to the resolver (no lookup at validation time).
     */
    @VisibleForTesting
    static boolean isAllowedHost(@NonNull String host) {
        String normalized = host.toLowerCase(Locale.US);
        while (normalized.endsWith(".")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        if (normalized.isEmpty()) {
            return false;
        }
        if ("localhost".equals(normalized) || normalized.endsWith(".localhost")) {
            return false;
        }
        boolean ipv6Literal = normalized.indexOf(':') >= 0;
        if (ipv6Literal || IPV4_LITERAL_PATTERN.matcher(normalized).matches()) {
            try {
                return !isBlockedAddress(InetAddress.getByName(normalized));
            } catch (UnknownHostException e) {
                return false;
            }
        }
        return true;
    }

    private static boolean isBlockedAddress(@NonNull InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress()
                || address.isLinkLocalAddress() || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return true;
        }
        byte[] raw = address.getAddress();
        if (raw.length == 4) {
            return isBlockedIpv4(raw, 0);
        }
        if (raw.length == 16) {
            if (isIpv4Mapped(raw)) {
                return isBlockedIpv4(raw, 12);
            }
            int first = raw[0] & 0xFF;
            if ((first & 0xFE) == 0xFC) {
                return true; // fc00::/7 unique local
            }
            if (first == 0xFE && (raw[1] & 0xC0) == 0x80) {
                return true; // fe80::/10 link-local
            }
            if (first == 0xFF) {
                return true; // ff00::/8 multicast
            }
        }
        return false;
    }

    private static boolean isIpv4Mapped(@NonNull byte[] raw) {
        for (int i = 0; i < 10; i++) {
            if (raw[i] != 0) {
                return false;
            }
        }
        return (raw[10] & 0xFF) == 0xFF && (raw[11] & 0xFF) == 0xFF;
    }

    private static boolean isBlockedIpv4(@NonNull byte[] raw, int offset) {
        int a = raw[offset] & 0xFF;
        int b = raw[offset + 1] & 0xFF;
        int c = raw[offset + 2] & 0xFF;
        if (a == 0 || a == 10 || a == 127) {
            return true; // 0/8, 10/8, 127/8
        }
        if (a == 169 && b == 254) {
            return true; // 169.254/16 link-local
        }
        if (a == 172 && b >= 16 && b <= 31) {
            return true; // 172.16/12
        }
        if (a == 192 && b == 168) {
            return true; // 192.168/16
        }
        if (a == 100 && b >= 64 && b <= 127) {
            return true; // 100.64/10 CGNAT
        }
        if (a == 192 && b == 0 && c == 0) {
            return true; // 192.0.0/24
        }
        return a >= 224; // multicast, reserved and broadcast
    }

    /**
     * Streaming multipart body. The declared length is the one computed from the file at
     * request build time; {@link #writeTo} fails if the file no longer matches it, so the
     * {@code Content-Length} header always equals the bytes actually sent.
     */
    private static final class MultipartRequestBody extends RequestBody {

        private final MediaType mediaType;
        private final byte[] header;
        private final byte[] trailer;
        private final File file;
        private final long declaredLength;

        MultipartRequestBody(@NonNull MediaType mediaType, @NonNull byte[] header,
                             @NonNull File file, @NonNull byte[] trailer) {
            this.mediaType = mediaType;
            this.header = header;
            this.file = file;
            this.trailer = trailer;
            this.declaredLength = (long) header.length + file.length() + trailer.length;
        }

        @Nullable
        @Override
        public MediaType contentType() {
            return mediaType;
        }

        @Override
        public long contentLength() {
            return declaredLength;
        }

        @Override
        public void writeTo(@NonNull BufferedSink sink) throws IOException {
            long written = 0L;
            sink.write(header);
            written += header.length;
            try (InputStream input = new FileInputStream(file)) {
                byte[] buffer = new byte[UPLOAD_BUFFER_SIZE];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    sink.write(buffer, 0, read);
                    written += read;
                }
            }
            sink.write(trailer);
            written += trailer.length;
            if (written != declaredLength) {
                throw new IOException("Attachment changed while uploading: declared "
                        + declaredLength + " bytes but read " + written);
            }
        }
    }

    @Nullable
    public String readAttachmentAsBase64(@NonNull AttachmentExtractor extractor, @NonNull String attachmentId) {
        try {
            File file = resolveAttachmentFile(extractor, attachmentId);
            if (file == null || !file.exists()) {
                return null;
            }
            long limit = Math.min(AttachmentPolicy.getMaxBase64Bytes(),
                    MAX_BASE64_TRANSPORT_BYTES);
            if (file.length() > limit) {
                return null;
            }

            try (FileInputStream fis = new FileInputStream(file)) {
                byte[] buffer = new byte[(int) file.length()];
                int offset = 0;
                int read;
                while (offset < buffer.length
                        && (read = fis.read(buffer, offset, buffer.length - offset)) != -1) {
                    offset += read;
                }
                if (offset < buffer.length) {
                    byte[] partial = new byte[offset];
                    System.arraycopy(buffer, 0, partial, 0, offset);
                    buffer = partial;
                }
                return Base64.encodeToString(buffer, Base64.NO_WRAP);
            }
        } catch (Exception e) {
            Log.e(TAG, "Error reading attachment as base64", e);
            return null;
        }
    }

    @Nullable
    public String getAttachmentThumbnail(@Nullable AttachmentInfo attachment) {
        if (attachment == null) {
            return null;
        }
        try {
            return attachment.getThumbnailBase64();
        } catch (Exception e) {
            Log.e(TAG, "Error reading attachment thumbnail", e);
            return null;
        }
    }

    @Nullable
    public String readLatestWhatsAppImage(@NonNull WhatsAppMediaResolver resolver, long notificationTimestamp) {
        return readLatestWhatsAppMedia(resolver, notificationTimestamp, "image");
    }

    public boolean hasWhatsAppMediaAccess(@NonNull WhatsAppMediaResolver resolver) {
        return validateWhatsAppMediaAccess(resolver);
    }
}
