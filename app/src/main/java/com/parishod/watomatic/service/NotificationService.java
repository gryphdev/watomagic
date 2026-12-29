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
