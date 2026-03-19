package com.parishod.watomagic.service;

import android.app.PendingIntent;
import android.content.res.Resources;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.text.SpannableString;
import android.text.TextUtils;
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

import static java.lang.Math.max;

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
     * Callback de grupo: envía solo la respuesta explícita del provider. Un fallo (KEEP, DISMISS,
     * SNOOZE, rate limit, timeout) queda en silencio, nunca cae al mensaje default.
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
    };

    private DbUtils dbUtils;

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
                    if (canReply(sbn) && shouldReply(sbn)) {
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

    private boolean canReply(StatusBarNotification sbn) {
        return isServiceEnabled() &&
                isSupportedPackage(sbn) &&
                NotificationUtils.isNewNotification(sbn) &&
                isGroupMessageAndReplyAllowed(sbn) &&
                canSendReplyNow(sbn);
    }

    private boolean shouldReply(StatusBarNotification sbn) {
        PreferencesManager prefs = PreferencesManager.getPreferencesInstance(this);
        boolean isGroup = isGroup(sbn);

        //Check contact based replies
        if (prefs.isContactReplyEnabled() && !isGroup) {
            //Title contains sender name (at least on WhatsApp)
            String senderName = sbn.getNotification().extras.getString("android.title");
            //Check if should reply to contact
            boolean isNameSelected =
                    (ContactsHelper.Companion.getInstance(this).hasContactPermission()
                            && prefs.getReplyToNames().contains(senderName)) ||
                            prefs.getCustomReplyNames().contains(senderName);
            if ((isNameSelected && prefs.isContactReplyBlacklistMode()) ||
                    !isNameSelected && !prefs.isContactReplyBlacklistMode()) {
                //If contact is on the list and contact reply is on blacklist mode, 
                // or contact is not in the list and reply is on whitelist mode,
                // we don't want to reply
                return false;
            }
        }

        //Check more conditions on future feature implementations

        //If we got here, all conditions to reply are met
        return true;
    }

    /**
     * Detecta el repost de WhatsApp (mismo key + body, pocos segundos después) para no
     * ejecutar dos veces el provider. Debe llamarse después de canReply/shouldReply, no antes.
     */
    private boolean isDuplicateNotification(StatusBarNotification sbn) {
        String text = null;
        android.app.Notification notification = sbn.getNotification();
        if (notification != null && notification.extras != null) {
            CharSequence body = notification.extras.getCharSequence(android.app.Notification.EXTRA_TEXT);
            text = (body != null) ? body.toString() : null;
        }
        String key = sbn.getKey();
        if (key == null) {
            key = sbn.getPackageName() + "|" + sbn.getId() + "|" + sbn.getTag();
        }
        return notificationDeduplicator.isDuplicate(key, text, sbn.getPostTime());
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        super.onStartCommand(intent, flags, startId);
        //START_STICKY  to order the system to restart your service as soon as possible when it was killed.
        return START_STICKY;
    }

    private void sendActualReply(StatusBarNotification sbn, NotificationWear notificationWear, String replyText) {
        // customRepliesData = CustomRepliesData.getInstance(this); // Initialize if other methods from it are needed beyond replyText

        RemoteInput finalRemoteIn = null;
        Intent localIntent = new Intent();
        localIntent.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
        Bundle localBundle = new Bundle(); // notificationWear.bundle;
        for (RemoteInput remoteIn : notificationWear.getRemoteInputs()) {
            if(remoteIn.getAllowFreeFormInput()) {
                finalRemoteIn = remoteIn;
                localBundle.putCharSequence(finalRemoteIn.getResultKey(), replyText);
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
                if (PreferencesManager.getPreferencesInstance(this).isShowNotificationEnabled()) {
                    NotificationHelper.getInstance(getApplicationContext()).sendNotification(sbn.getNotification().extras.getString("android.title"), sbn.getNotification().extras.getString("android.text"), sbn.getPackageName());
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
        final String fallbackReplyText = replyText;
        final boolean isGroup = isGroup(sbn);
        CharSequence incomingMessageChars = sbn.getNotification().extras.getCharSequence(android.app.Notification.EXTRA_TEXT);
        String incomingMessage = (incomingMessageChars != null) ? incomingMessageChars.toString() : null;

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

        provider.generateReply(this, notificationData, new ReplyProvider.ReplyCallback() {
            @Override
            public void onSuccess(@NonNull String reply) {
                sendActualReply(sbn, notificationWear, reply);
            }

            @Override
            public void onFailure(@NonNull String error) {
                Log.e(TAG, "Reply generation failed: " + error);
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

    private boolean isSupportedPackage(StatusBarNotification sbn) {
        return PreferencesManager.getPreferencesInstance(this)
                .getEnabledApps()
                .contains(sbn.getPackageName());
    }

    private boolean canSendReplyNow(StatusBarNotification sbn) {
        // Do not reply to consecutive notifications from same person/group that arrive in below time
        // This helps to prevent infinite loops when users on both end uses watomagic or similar app
        int DELAY_BETWEEN_REPLY_IN_MILLISEC = 10 * 1000;

        String title = NotificationUtils.getTitle(sbn);
        String selfDisplayName = sbn.getNotification().extras.getString("android.selfDisplayName");
        if (title != null && title.equalsIgnoreCase(selfDisplayName)) { //to protect double reply in case where if notification is not dismissed and existing notification is updated with our reply
            return false;
        }
        if (dbUtils == null) {
            dbUtils = new DbUtils(getApplicationContext());
        }
        long timeDelay = PreferencesManager.getPreferencesInstance(this).getAutoReplyDelay();
        return (System.currentTimeMillis() - dbUtils.getLastRepliedTime(sbn.getPackageName(), title) >= max(timeDelay, DELAY_BETWEEN_REPLY_IN_MILLISEC));
    }

    private boolean isGroupMessageAndReplyAllowed(StatusBarNotification sbn) {
        if (isGroup(sbn)) {
            // Los grupos se observan (bot.js -> ignored_reason=group); sendReply nunca responde.
            return true;
        }
        String rawTitle = NotificationUtils.getTitleRaw(sbn);
        //android.text returning SpannableString
        SpannableString rawText = SpannableString.valueOf("" + sbn.getNotification().extras.get("android.text"));
        // Detect possible group media message by checking for colon and a media placeholder
        // (image, document, audio or video) instead of only the camera emoji #181
        String rawTextValue = rawText != null ? rawText.toString() : null;
        boolean isPossiblyAnImageGrpMsg = ((rawTitle != null) && (": ".contains(rawTitle) || "@ ".contains(rawTitle)))
                && com.parishod.watomagic.botjs.MediaPlaceholderDetector.detectMediaKind(
                        sbn.getPackageName(), rawTextValue) != null;
        return !isPossiblyAnImageGrpMsg;
    }

    private boolean isGroup(StatusBarNotification sbn) {
        return sbn.getNotification().extras.getBoolean("android.isGroupConversation", false);
    }

    private boolean isServiceEnabled() {
        return PreferencesManager.getPreferencesInstance(this).isServiceEnabled();
    }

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
