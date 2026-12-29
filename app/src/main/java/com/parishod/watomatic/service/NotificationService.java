package com.parishod.watomagic.service;

import static com.parishod.watomagic.model.utils.Constants.CUSTOM_AI_PROVIDER_NAME;
import static com.parishod.watomagic.model.utils.Constants.DEFAULT_LLM_MODEL;
import static com.parishod.watomagic.model.utils.Constants.DEFAULT_LLM_PROMPT;

import android.app.PendingIntent;
import android.content.res.Resources;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;
import android.widget.Toast;
// import Constants.kt
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.HashMap;
import java.util.Map;
import com.parishod.watomatic.model.utils.Constants;


import androidx.annotation.NonNull;
import androidx.core.app.RemoteInput;

import com.parishod.watomagic.NotificationWear;
import com.parishod.watomagic.R;
import com.parishod.watomagic.model.CustomRepliesData;
import com.parishod.watomagic.model.preferences.PreferencesManager;
import com.parishod.watomagic.model.utils.ContactsHelper;
import com.parishod.watomagic.model.utils.DbUtils;
import com.parishod.watomagic.model.utils.NotificationHelper;
import com.parishod.watomagic.model.utils.NotificationUtils;
import com.parishod.watomagic.replyproviders.BotJsReplyProvider;
import com.parishod.watomagic.replyproviders.ReplyProvider;
import com.parishod.watomagic.replyproviders.ReplyProviderFactory;
import com.parishod.watomagic.replyproviders.model.NotificationData;


import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

public class NotificationService extends NotificationListenerService {
    private static final String TAG = NotificationService.class.getSimpleName();

    /**
     * Qué hacer con una notificación: responder, solo observar (bot JS sin enviar),
     * responder solo si el provider da texto explícito, o descartar.
     */
    enum ReplyAction { SEND, OBSERVE, REPLY, DROP }

    /**
     * Decisión pura, sin Android, para poder testearla. Los grupos siempre ejecutan el provider
     * (para que bot.js postee); el toggle solo decide si además se responde con una respuesta
     * explícita. Los directos siguen el flujo normal.
     */
    static ReplyAction decideReplyAction(boolean isGroup, boolean isBotJsProvider, boolean allowGroupReply) {
        if (!isGroup) {
            return ReplyAction.SEND;
        }
        if (allowGroupReply) {
            return ReplyAction.REPLY;
        }
        return isBotJsProvider ? ReplyAction.OBSERVE : ReplyAction.DROP;
    }

    /**
     * Callback de grupo: envía solo la respuesta explícita del provider. Un skip o un
     * fallo (rate limit, timeout, acción inválida) queda en silencio, nunca cae al
     * mensaje default.
     */
    static ReplyProvider.ReplyCallback groupReplyCallback(Consumer<String> sendReply) {
        return new ReplyProvider.ReplyCallback() {
            @Override
            public void onSuccess(@NonNull String reply) {
                if (reply == null || reply.trim().isEmpty()) {
                    Log.d(TAG, "Grupo con respuesta vacía; se suprime el envío");
                    return;
                }
                sendReply.accept(reply);
            }

            @Override
            public void onFailure(@NonNull String error) {
                Log.d(TAG, "Grupo sin respuesta explícita: " + error);
            }

            @Override
            public void onSkip() {
                Log.d(TAG, "Grupo sin respuesta explícita: skip");
            }
        };
    }

    /**
     * Callback de chat directo: onSuccess envía la respuesta del provider; onSkip no
     * envía nada (KEEP/DISMISS/SNOOZE/REPLY vacío no son fallas); onFailure envía el
     * fallback seguro configurado/resuelto.
     */
    static ReplyProvider.ReplyCallback directReplyCallback(Consumer<String> sendReply,
                                                           Consumer<String> sendFallback) {
        return new ReplyProvider.ReplyCallback() {
            @Override
            public void onSuccess(@NonNull String reply) {
                sendReply.accept(reply);
            }

            @Override
            public void onFailure(@NonNull String error) {
                Log.e(TAG, "Reply generation failed: " + error);
                sendFallback.accept(error);
            }

            @Override
            public void onSkip() {
                Log.d(TAG, "Direct reply skipped; no fallback sent");
            }
        };
    }

    private static final ReplyProvider.ReplyCallback NO_OP_CALLBACK = new ReplyProvider.ReplyCallback() {
        @Override
        public void onSuccess(@NonNull String reply) {
            Log.d(TAG, "Grupo observado; respuesta suprimida");
        }

        @Override
        public void onFailure(@NonNull String error) {
            Log.d(TAG, "Grupo observado sin respuesta: " + error);
        }

        @Override
        public void onSkip() {
            Log.d(TAG, "Grupo observado sin respuesta: skip");
        }
    };

    private DbUtils dbUtils;
    private NotificationReplyDecider replyDecider;

    private NotificationReplyDecider getReplyDecider() {
        if (replyDecider == null) {
            if (dbUtils == null) {
                dbUtils = new DbUtils(getApplicationContext());
            }
            replyDecider = new NotificationReplyDecider(
                    PreferencesManager.getPreferencesInstance(this),
                    dbUtils,
                    ContactsHelper.Companion.getInstance(this));
        }
        return replyDecider;
    }

    private final NotificationDeduplicator notificationDeduplicator = new NotificationDeduplicator();

    /**
     * Single-thread queue for the whole reply pipeline. It preserves notification
     * order, keeps DB access, attachment extraction and disk I/O off the main
     * thread (and therefore out of {@code onNotificationPosted}), and is tied to
     * the service lifecycle so it never leaks a {@link Context}.
     */
    private final Object replyQueueLock = new Object();
    private ExecutorService replyExecutor;

    private ExecutorService getReplyExecutor() {
        synchronized (replyQueueLock) {
            if (replyExecutor == null || replyExecutor.isShutdown()) {
                replyExecutor = Executors.newSingleThreadExecutor(runnable -> {
                    Thread thread = new Thread(runnable, "notification-reply");
                    thread.setPriority(Thread.NORM_PRIORITY - 1);
                    thread.setDaemon(true);
                    return thread;
                });
            }
            return replyExecutor;
        }
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        super.onNotificationPosted(sbn);
        try {
            getReplyExecutor().execute(() -> {
                try {
                    NotificationReplyDecider decider = getReplyDecider();
                    if (decider.canReply(sbn) && decider.shouldReply(sbn)) {
                        if (isDuplicateNotification(sbn)) {
                            Log.d(TAG, "Skipping duplicate notification update");
                            return;
                        }
                        sendReply(sbn);
                    }
                } catch (Exception e) {
                    Log.e(TAG, "Error processing notification", e);
                }
            });
        } catch (RejectedExecutionException e) {
            Log.w(TAG, "Reply queue rejected notification", e);
        }
    }

    @Override
    public void onDestroy() {
        synchronized (replyQueueLock) {
            if (replyExecutor != null) {
                // Graceful shutdown: notifications already queued are still processed.
                replyExecutor.shutdown();
                replyExecutor = null;
            }
        }
        super.onDestroy();
    }

    /**
     * Detecta el repost de WhatsApp (mismo key + body, pocos segundos después) para no
     * ejecutar dos veces el provider. Debe llamarse después de canReply/shouldReply, no antes.
     */
    private boolean isDuplicateNotification(StatusBarNotification sbn) {
        String text = NotificationUtils.getNotificationBody(sbn);
        String key = sbn.getKey();
        if (key == null) {
            key = sbn.getPackageName() + "|" + sbn.getId() + "|" + sbn.getTag();
        }
        return notificationDeduplicator.isDuplicate(key, text, sbn.getPostTime());
    }

    private boolean isGroup(StatusBarNotification sbn) {
        return sbn.getNotification().extras.getBoolean("android.isGroupConversation", false);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        super.onStartCommand(intent, flags, startId);
        //START_STICKY  to order the system to restart your service as soon as possible when it was killed.
        return START_STICKY;
    }

    private void sendActualReply(StatusBarNotification sbn, NotificationWear notificationWear, String replyText) {
        // customRepliesData = CustomRepliesData.getInstance(this); // Initialize if other methods from it are needed beyond replyText
        String replyToSend = sanitizeReplyText(replyText);
        if (replyToSend == null) {
            Log.w(TAG, "Reply text is empty after sanitization; skipping send");
            return;
        }

        RemoteInput finalRemoteIn = null;
        Intent localIntent = new Intent();
        localIntent.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
        Bundle localBundle = new Bundle(); // notificationWear.bundle;
        for (RemoteInput remoteIn : notificationWear.getRemoteInputs()) {
            if(remoteIn.getAllowFreeFormInput()) {
                finalRemoteIn = remoteIn;
                localBundle.putCharSequence(finalRemoteIn.getResultKey(), replyToSend);
                break;
            }
        }

        if(finalRemoteIn == null ) return;
        RemoteInput.addResultsToIntent(new RemoteInput[]{ finalRemoteIn }, localIntent, localBundle);

        try {
            if (notificationWear.getPendingIntent() != null) {
                if (dbUtils == null) {
                    dbUtils = new DbUtils(getApplicationContext());
                }
                dbUtils.logReply(sbn, NotificationUtils.getTitle(sbn));
                
                // Use ReplyService to send the reply in foreground
                /*Intent replyServiceIntent = new Intent(this, ReplyService.class);
                replyServiceIntent.putExtra("pendingIntent", notificationWear.getPendingIntent());
                replyServiceIntent.putExtra("fillInIntent", localIntent);
                
                try {
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                        startForegroundService(replyServiceIntent);
                    } else {
                        startService(replyServiceIntent);
                    }
                } catch (Exception e) {
                    Log.e(TAG, "Failed to start ReplyService: " + e.getMessage());
                    // Fallback to direct send if service start fails (though likely to fail for FB)
                    notificationWear.getPendingIntent().send(this, 0, localIntent);
                }*/

                notificationWear.getPendingIntent().send(this, 0, localIntent);
                Log.i(TAG, "Reply sent: " + replyToSend);
                if (PreferencesManager.getPreferencesInstance(this).isShowNotificationEnabled()) {
                    NotificationHelper.getInstance(getApplicationContext()).sendNotification(
                            sbn.getNotification().extras.getString("android.title"),
                            NotificationUtils.getNotificationBody(sbn),
                            sbn.getPackageName());
                }
                cancelNotification(sbn.getKey());
                if (canPurgeMessages()) {
                    dbUtils.purgeMessageLogs();
                    PreferencesManager.getPreferencesInstance(this).setPurgeMessageTime(System.currentTimeMillis());
                }
            }
        } catch (PendingIntent.CanceledException e) {
            Log.e(TAG, "sendActualReply error: " + e.getLocalizedMessage());
        }
    }

    private void sendReply(StatusBarNotification sbn) {
        final NotificationWear notificationWear = NotificationUtils.extractWearNotification(sbn);
        if (notificationWear.getRemoteInputs().isEmpty()) {
            return;
        }

        PreferencesManager preferencesManager = PreferencesManager.getPreferencesInstance(this);
        CustomRepliesData customRepliesData = CustomRepliesData.getInstance(this);
        String replyText = customRepliesData.getTextToSendOrElse();
        if (preferencesManager.isAnyAiRepliesEnabled()) {
            try {
                replyText = getString(R.string.auto_reply_default_message);
            } catch (Resources.NotFoundException e) {
                replyText = "I am currently busy. Will reply later.";
            }
        }
        String configuredFallback = preferencesManager.getFallbackMessage();
        if (configuredFallback != null && !configuredFallback.trim().isEmpty()) {
            replyText = configuredFallback;
        }
        String safeDefaultFallback;
        try {
            safeDefaultFallback = getString(R.string.bot_fallback_message);
        } catch (Resources.NotFoundException e) {
            safeDefaultFallback = DEFAULT_SAFE_FALLBACK;
        }
        final String fallbackReplyText = safeFallbackMessage(replyText, safeDefaultFallback);
        final boolean isGroup = isGroup(sbn);
        String incomingMessage = NotificationUtils.getNotificationBody(sbn);

        // Extract attachments if bot is enabled and attachment access is allowed
        java.util.List<com.parishod.watomagic.replyproviders.model.AttachmentInfo> attachments = 
            java.util.Collections.emptyList();
        if (preferencesManager.isBotJsEnabled() && preferencesManager.isBotJsAttachmentAccessEnabled()) {
            com.parishod.watomagic.botjs.AttachmentExtractor extractor = 
                new com.parishod.watomagic.botjs.AttachmentExtractor(this);
            attachments = extractor.extractAttachments(sbn);
        }

        boolean mediaPlaceholder = com.parishod.watomagic.botjs.MediaPlaceholderDetector.isMediaPlaceholder(
                sbn.getPackageName(),
                incomingMessage,
                !attachments.isEmpty()
        );

        NotificationData notificationData = new NotificationData(
                sbn,
                notificationWear,
                incomingMessage,
                fallbackReplyText,
                attachments,
                mediaPlaceholder,
                isGroup
        );

        ReplyProvider provider = ReplyProviderFactory.getProvider(preferencesManager);
        ReplyAction action = decideReplyAction(
                isGroup,
                provider instanceof BotJsReplyProvider,
                preferencesManager.isGroupReplyEnabled());
        if (action == ReplyAction.OBSERVE) {
            // Grupo sin permiso de respuesta: ejecutar el bot para el ignored_reason=group
            // y suprimir cualquier respuesta.
            provider.generateReply(this, notificationData, NO_OP_CALLBACK);
            return;
        }
        if (action == ReplyAction.REPLY) {
            // Grupo con permiso: responder solo si el provider devuelve texto explícito;
            // un onFailure se queda en silencio (nunca el mensaje default).
            provider.generateReply(this, notificationData,
                    groupReplyCallback(reply -> sendActualReply(sbn, notificationWear, reply)));
            return;
        }
        if (action == ReplyAction.DROP) {
            return;
        }

        provider.generateReply(this, notificationData,
                directReplyCallback(
                        reply -> sendActualReply(sbn, notificationWear, reply),
                        error -> sendActualReply(sbn, notificationWear, fallbackReplyText)));
    }

    static final int MAX_REPLY_LENGTH = 2000;
    private static final String TRUNCATION_SUFFIX = "…";
    private static final String DEFAULT_SAFE_FALLBACK =
            "Perdón, no llegué a responder bien. ¿Me escribís de nuevo en unos segundos?";

    /**
     * Resuelve el fallback de chat directo: si quedó vacío o es el mensaje legado
     * ("Uhm..." / "algo falló"), lo reemplaza por un texto amigable y seguro.
     */
    static String safeFallbackMessage(String resolvedFallback, String safeDefault) {
        if (resolvedFallback == null
                || resolvedFallback.trim().isEmpty()
                || isLegacyFallback(resolvedFallback)) {
            if (safeDefault != null && !safeDefault.trim().isEmpty()) {
                return safeDefault;
            }
            return DEFAULT_SAFE_FALLBACK;
        }
        return resolvedFallback;
    }

    private static boolean isLegacyFallback(String text) {
        String normalized = text.toLowerCase(Locale.ROOT);
        return normalized.contains("uhm") || normalized.contains("algo fall");
    }

    /**
     * Preserva multilínea y trunca de forma segura hasta {@link #MAX_REPLY_LENGTH}
     * sin partir pares surrogate. Devuelve null si el texto queda vacío.
     */
    static String sanitizeReplyText(String replyText) {
        if (replyText == null || replyText.trim().isEmpty()) {
            return null;
        }
        if (replyText.length() <= MAX_REPLY_LENGTH) {
            return replyText;
        }
        int limit = MAX_REPLY_LENGTH - TRUNCATION_SUFFIX.length();
        if (limit > 0 && Character.isHighSurrogate(replyText.charAt(limit - 1))) {
            limit--;
        }
        return replyText.substring(0, limit) + TRUNCATION_SUFFIX;
    }

    private void fetchAiReply(StatusBarNotification sbn, NotificationWear notificationWear, String incomingMessage, String fallbackReplyText) {
        PreferencesManager prefs = PreferencesManager.getPreferencesInstance(this);

        // Determine which backend API to use based on the selected reply method
        String apiKey;
        String provider;
        String baseUrl;

        if (prefs.isAutomaticAiRepliesEnabled()) {
            // Automatic AI: Use server-side API (Atomatic backend)
            Log.d(TAG, "Using Automatic AI (server-based) backend");
            fetchAtomaticAiReply(sbn, notificationWear, incomingMessage, fallbackReplyText);
            return;
        } else if (prefs.isByokRepliesEnabled()) {
            // BYOK: Use user's own API key with configured provider
            Log.d(TAG, "Using BYOK (client-based) backend");
            apiKey = prefs.getOpenAIApiKey();
            provider = prefs.getOpenApiSource();
            if (provider == null) provider = "OpenAI";
        } else {
            // No AI mode enabled, use fallback
            sendActualReply(sbn, notificationWear, fallbackReplyText);
            return;
        }

        // BYOK flow continues here
        String model = prefs.getSelectedOpenAIModel();
        String systemPrompt = prefs.getOpenAICustomPrompt();
        if (systemPrompt == null || systemPrompt.trim().isEmpty()) systemPrompt = DEFAULT_LLM_PROMPT;
        if (model == null || model.isEmpty()) model = DEFAULT_LLM_MODEL;

        baseUrl = Constants.INSTANCE.getPROVIDER_URLS().get(provider);
        if (CUSTOM_AI_PROVIDER_NAME.equals(provider)) {
            baseUrl = prefs.getCustomOpenAIApiUrl();
        }
        if (baseUrl == null) baseUrl = "https://api.openai.com/";

        if (!baseUrl.endsWith("/")) baseUrl += "/";

        OpenAIService service = RetrofitInstance.getOpenAIRetrofitInstance(baseUrl).create(OpenAIService.class);

        if ("Claude".equals(provider)) {
            fetchClaudeReply(service, baseUrl, apiKey, model, systemPrompt, incomingMessage, sbn, notificationWear, fallbackReplyText);
        } else if ("Gemini".equals(provider)) {
            fetchGeminiReply(service, baseUrl, apiKey, model, systemPrompt, incomingMessage, sbn, notificationWear, fallbackReplyText);
        } else {
            // OpenAI, Grok, DeepSeek, Mistral, Custom
            fetchOpenAiCompatibleReply(service, apiKey, model, systemPrompt, incomingMessage, sbn, notificationWear, fallbackReplyText);
        }
    }

    private void fetchAtomaticAiReply(StatusBarNotification sbn, NotificationWear notificationWear, String incomingMessage, String fallbackReplyText) {
        // Call the method without retry flag (first attempt)
        fetchAtomaticAiReplyInternal(sbn, notificationWear, incomingMessage, fallbackReplyText, false);
    }

    private void fetchAtomaticAiReplyInternal(StatusBarNotification sbn, NotificationWear notificationWear, String incomingMessage, String defaultReply, boolean isRetryAfterTokenRefresh) {
        PreferencesManager prefs = PreferencesManager.getPreferencesInstance(this);

        String fallbackReply;
        if(!TextUtils.isEmpty(prefs.getFallbackMessage())){
            fallbackReply = prefs.getFallbackMessage();
        } else {
            fallbackReply = defaultReply;
        }
        // Get Firebase ID token
        String firebaseToken = prefs.getFirebaseToken();

        if (firebaseToken == null || firebaseToken.trim().isEmpty()) {
            Log.e(TAG, "Firebase token not available, falling back to default reply");
            sendActualReply(sbn, notificationWear, fallbackReply);
            return;
        }

        // Create the request
        AtomaticAIRequest request = new AtomaticAIRequest(incomingMessage, prefs.getAtomaticAICustomPrompt());

        // Create the service
        AtomaticAIService service = RetrofitInstance.getAtomaticAIRetrofitInstance()
                .create(AtomaticAIService.class);

        // Make the API call
        String authHeader = "Bearer " + firebaseToken;
        Log.d(TAG, "Atomatic AI API call - isRetry: " + isRetryAfterTokenRefresh);

        service.getAIReply(authHeader, "application/json", request).enqueue(new Callback<AtomaticAIResponse>() {
            @Override
            public void onResponse(@NonNull Call<AtomaticAIResponse> call, @NonNull Response<AtomaticAIResponse> response) {
                if (response.isSuccessful() && response.body() != null) {
                    AtomaticAIResponse aiResponse = response.body();
                    String reply = aiResponse.getReply();
                    int remainingAtoms = aiResponse.getRemainingAtoms();

                    if (reply != null && !reply.trim().isEmpty()) {
                        Log.i(TAG, "Atomatic AI successful response. Remaining atoms: " + remainingAtoms);
                        prefs.setRemainingAtoms(remainingAtoms);
                        checkAndNotifyQuotaExhausted(remainingAtoms);
                        sendActualReply(sbn, notificationWear, reply);
                    } else {
                        Log.e(TAG, "Atomatic AI returned empty reply, using fallback");
                        sendActualReply(sbn, notificationWear, fallbackReply);
                    }
                } else {
                    // Check if this is an authentication error (401 or 403)
                    boolean isAuthError = response.code() == 401 || response.code() == 403;

                    // Try to parse error response
                    if (!isAuthError && response.errorBody() != null) {
                        AtomaticAIErrorResponse errorResponse = RetrofitInstance.parseAtomaticAIError(response);
                        if (errorResponse != null) {
                            isAuthError = errorResponse.isAuthError();
                            Log.e(TAG, "Atomatic AI error: " + errorResponse.getMessage());
                        }
                    }

                    // If it's an auth error and we haven't retried yet, refresh token and retry
                    if (isAuthError && !isRetryAfterTokenRefresh) {
                        Log.w(TAG, "Atomatic AI authentication failed (code: " + response.code() + "). Attempting token refresh...");
                        handleTokenExpirationAndRetry(sbn, notificationWear, incomingMessage, fallbackReply);
                    } else {
                        // Either not an auth error, or already retried - use fallback
                        if (isRetryAfterTokenRefresh) {
                            Log.e(TAG, "Atomatic AI still failed after token refresh, using fallback");
                        } else {
                            Log.e(TAG, "Atomatic AI API failed: " + response.code() + " " + response.message());
                        }
                        sendActualReply(sbn, notificationWear, fallbackReply);
                    }
                }
            }

            @Override
            public void onFailure(@NonNull Call<AtomaticAIResponse> call, @NonNull Throwable t) {
                Log.e(TAG, "Atomatic AI API network error", t);
                sendActualReply(sbn, notificationWear, defaultReply);
            }
        });
    }

    private void handleTokenExpirationAndRetry(StatusBarNotification sbn, NotificationWear notificationWear, String incomingMessage, String fallbackReplyText) {
        Log.i(TAG, "Handling token expiration - refreshing Firebase token...");

        // Refresh token asynchronously to avoid blocking the main thread
        FirebaseTokenRefresher.refreshTokenAsync(this, new FirebaseTokenRefresher.TokenRefreshCallback() {
            @Override
            public void onSuccess(String newToken) {
                Log.i(TAG, "Token refresh successful. Retrying Atomatic AI request...");
                // Retry the request with the new token (pass true to indicate this is a retry)
                fetchAtomaticAiReplyInternal(sbn, notificationWear, incomingMessage, fallbackReplyText, true);
            }

            @Override
            public void onFailure(String error) {
                Log.e(TAG, "Token refresh failed: " + error + ". Using fallback reply.");
                sendActualReply(sbn, notificationWear, fallbackReplyText);
            }
        });
    }

    private void fetchClaudeReply(OpenAIService service, String baseUrl, String apiKey, String model, String systemPrompt, String incomingMessage, StatusBarNotification sbn, NotificationWear notificationWear, String fallbackReplyText) {
        JsonObject requestBody = new JsonObject();
        requestBody.addProperty("model", model);
        requestBody.addProperty("max_tokens", 1024);
        requestBody.addProperty("system", systemPrompt);

        JsonArray messages = new JsonArray();
        JsonObject userMessage = new JsonObject();
        userMessage.addProperty("role", "user");
        userMessage.addProperty("content", incomingMessage);
        messages.add(userMessage);
        requestBody.add("messages", messages);

        Map<String, String> headers = new HashMap<>();
        headers.put("x-api-key", apiKey);
        headers.put("anthropic-version", "2023-06-01");
        headers.put("content-type", "application/json");

        String url = baseUrl + "v1/messages";

        service.getClaudeCompletion(url, headers, requestBody).enqueue(new Callback<JsonObject>() {
            @Override
            public void onResponse(@NonNull Call<JsonObject> call, @NonNull Response<JsonObject> response) {
                if (response.isSuccessful() && response.body() != null) {
                    try {
                        JsonArray content = response.body().getAsJsonArray("content");
                        if (content != null && content.size() > 0) {
                            String reply = content.get(0).getAsJsonObject().get("text").getAsString();
                            sendActualReply(sbn, notificationWear, reply);
                            return;
                        }
                    } catch (Exception e) {
                        Log.e(TAG, "Error parsing Claude response", e);
                    }
                }
                Log.e(TAG, "Claude API failed: " + response.code() + " " + response.message());
                sendActualReply(sbn, notificationWear, fallbackReplyText);
            }

            @Override
            public void onFailure(@NonNull Call<JsonObject> call, @NonNull Throwable t) {
                Log.e(TAG, "Claude API network error", t);
                sendActualReply(sbn, notificationWear, fallbackReplyText);
            }
        });
    }

    private void fetchGeminiReply(OpenAIService service, String baseUrl, String apiKey, String model, String systemPrompt, String incomingMessage, StatusBarNotification sbn, NotificationWear notificationWear, String fallbackReplyText) {
        JsonObject requestBody = new JsonObject();
        JsonArray contents = new JsonArray();
        JsonObject contentObj = new JsonObject();
        JsonArray parts = new JsonArray();
        JsonObject part = new JsonObject();
        // Combine system prompt and user message for simplicity
        part.addProperty("text", systemPrompt + "\n\nUser: " + incomingMessage);
        parts.add(part);
        contentObj.add("parts", parts);
        contents.add(contentObj);
        requestBody.add("contents", contents);

        String url = baseUrl + "v1beta/models/" + model + ":generateContent";

        service.getGeminiCompletion(url, apiKey, requestBody).enqueue(new Callback<JsonObject>() {
            @Override
            public void onResponse(@NonNull Call<JsonObject> call, @NonNull Response<JsonObject> response) {
                if (response.isSuccessful() && response.body() != null) {
                    try {
                        JsonArray candidates = response.body().getAsJsonArray("candidates");
                        if (candidates != null && candidates.size() > 0) {
                            JsonObject candidate = candidates.get(0).getAsJsonObject();
                            JsonObject content = candidate.getAsJsonObject("content");
                            JsonArray parts = content.getAsJsonArray("parts");
                            if (parts != null && parts.size() > 0) {
                                String reply = parts.get(0).getAsJsonObject().get("text").getAsString();
                                sendActualReply(sbn, notificationWear, reply);
                                return;
                            }
                        }
                    } catch (Exception e) {
                        Log.e(TAG, "Error parsing Gemini response", e);
                    }
                }
                Log.e(TAG, "Gemini API failed: " + response.code() + " " + response.message());
                sendActualReply(sbn, notificationWear, fallbackReplyText);
            }

            @Override
            public void onFailure(@NonNull Call<JsonObject> call, @NonNull Throwable t) {
                Log.e(TAG, "Gemini API network error", t);
                sendActualReply(sbn, notificationWear, fallbackReplyText);
            }
        });
    }

    private void fetchOpenAiCompatibleReply(OpenAIService service, String apiKey, String model, String systemPrompt, String incomingMessage, StatusBarNotification sbn, NotificationWear notificationWear, String fallbackReplyText) {
        List<Message> messages = new ArrayList<>();
        messages.add(new Message("system", systemPrompt));
        messages.add(new Message("user", incomingMessage));

        OpenAIRequest request = new OpenAIRequest(model, messages);
        String bearerToken = "Bearer " + apiKey;

        service.getChatCompletion(bearerToken, request).enqueue(new Callback<OpenAIResponse>() {
            @Override
            public void onResponse(@NonNull Call<OpenAIResponse> call, @NonNull Response<OpenAIResponse> response) {
                if (response.isSuccessful() && response.body() != null &&
                    response.body().getChoices() != null && !response.body().getChoices().isEmpty() &&
                    response.body().getChoices().get(0).getMessage() != null &&
                    response.body().getChoices().get(0).getMessage().getContent() != null) {

                    String aiReply = response.body().getChoices().get(0).getMessage().getContent().trim();
                    Log.i(TAG, "OpenAI/Compatible successful response: " + aiReply);
                    sendActualReply(sbn, notificationWear, aiReply);
                } else {
                    Log.e(TAG, "OpenAI/Compatible API failed: " + response.code() + " " + response.message());
                    // Fallback to default reply
                    sendActualReply(sbn, notificationWear, fallbackReplyText);
                }
            }

            @Override
            public void onFailure(@NonNull Call<OpenAIResponse> call, @NonNull Throwable t) {
                Log.e(TAG, "OpenAI/Compatible API network error", t);
                sendActualReply(sbn, notificationWear, fallbackReplyText);
            }
        });
    }

    private boolean canPurgeMessages() {
        //Added L to avoid numeric overflow expression
        //https://stackoverflow.com/questions/43801874/numeric-overflow-in-expression-manipulating-timestamps
        long daysBeforePurgeInMS = 30 * 24 * 60 * 60 * 1000L;
        return (System.currentTimeMillis() - PreferencesManager.getPreferencesInstance(this).getLastPurgedTime()) > daysBeforePurgeInMS;
    }

    // Decision logic (canReply, shouldReply, isSupportedPackage, canSendReplyNow,
    // isGroupMessageAndReplyAllowed, isServiceEnabled) is in NotificationReplyDecider.

    @Override
    public void onListenerDisconnected() {
        super.onListenerDisconnected();
        Log.d(TAG, "Listener disconnected! Requesting rebind...");
        ComponentName componentName = new ComponentName(this, NotificationService.class);
        requestRebind(componentName);
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        Toast.makeText(getApplicationContext(), "Listener connected!", Toast.LENGTH_SHORT).show();
    }

}
