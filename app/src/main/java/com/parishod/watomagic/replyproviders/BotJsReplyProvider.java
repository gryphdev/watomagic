package com.parishod.watomagic.replyproviders;

import android.content.Context;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import androidx.annotation.NonNull;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.parishod.watomagic.botjs.BotExecutionException;
import com.parishod.watomagic.botjs.BotJsEngine;
import com.parishod.watomagic.botjs.BotLogCapture;
import com.parishod.watomagic.botjs.BotValidator;
import com.parishod.watomagic.botjs.RateLimiter;
import com.parishod.watomagic.model.preferences.PreferencesManager;
import com.parishod.watomagic.replyproviders.model.NotificationData;
import com.parishod.watomagic.model.utils.NotificationUtils;
import com.parishod.watomagic.service.NotificationService;

import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Provider de respuestas usando bots JavaScript personalizados
 * Ejecuta bots JavaScript localmente usando Rhino
 */
public class BotJsReplyProvider implements ReplyProvider {
    private static final String TAG = "BotJsReplyProvider";
    private static final String BOT_FILE_NAME = "active-bot.js";
    // Presupuestos separados: ráfagas de grupos no deben ahogar a los directos
    private static final int MAX_DIRECT_EXECUTIONS_PER_MINUTE = 100;
    private static final int MAX_GROUP_EXECUTIONS_PER_MINUTE = 30;
    private static final long RATE_LIMIT_WINDOW_MS = 60000; // 1 minuto

    // Rate limiters compartidos para todas las instancias
    private static final RateLimiter directRateLimiter = new RateLimiter(
        MAX_DIRECT_EXECUTIONS_PER_MINUTE,
        RATE_LIMIT_WINDOW_MS
    );
    private static final RateLimiter groupRateLimiter = new RateLimiter(
        MAX_GROUP_EXECUTIONS_PER_MINUTE,
        RATE_LIMIT_WINDOW_MS
    );

    static RateLimiter rateLimiterFor(boolean isGroup) {
        return isGroup ? groupRateLimiter : directRateLimiter;
    }

    // Pool acotado + serialización por chat para no abrir un hilo por notificación
    // ni responder fuera de orden dentro de un mismo remitente/grupo.
    private static final int MAX_CONCURRENT_BOT_EXECUTIONS = 4;
    private static final ExecutorService BOT_EXECUTOR = Executors.newFixedThreadPool(
            MAX_CONCURRENT_BOT_EXECUTIONS,
            runnable -> {
                Thread thread = new Thread(runnable, "bot-js-reply");
                thread.setPriority(Thread.NORM_PRIORITY - 1);
                thread.setDaemon(true);
                return thread;
            }
    );
    private static final KeyedSerialExecutor SERIAL_EXECUTOR =
            new KeyedSerialExecutor(BOT_EXECUTOR);

    private final Gson gson = new Gson();

    @Override
    public void generateReply(Context context,
                             NotificationData notificationData,
                             ReplyCallback callback) {
        try {
            SERIAL_EXECUTOR.execute(chatKey(notificationData), () ->
                    executeBot(context, notificationData, callback));
        } catch (RuntimeException e) {
            Log.e(TAG, "Could not enqueue bot execution", e);
            callback.onFailure("Bot execution error: " + e.getMessage());
        }
    }

    private void executeBot(Context context,
                            NotificationData notificationData,
                            ReplyCallback callback) {
        try {
            // Log de inicio de ejecución
            if (BotLogCapture.isEnabled()) {
                String title = NotificationUtils.getTitle(notificationData.getStatusBarNotification());
                String packageName = notificationData.getStatusBarNotification().getPackageName();
                String notifInfo = String.format("Bot execution started for: %s (package: %s)",
                        title != null ? title : "unknown",
                        packageName);
                BotLogCapture.addLog("info", notifInfo);
            }

            // Verificar rate limiting (presupuesto propio para grupos)
            if (!rateLimiterFor(notificationData.isGroup()).tryAcquire()) {
                Log.w(TAG, "Rate limit exceeded, skipping bot execution");
                if (BotLogCapture.isEnabled()) {
                    BotLogCapture.addLog("warn", "Rate limit exceeded - bot execution skipped");
                }
                callback.onFailure("Rate limit exceeded");
                return;
            }

            // Cargar bot.js desde almacenamiento interno
            String jsCode = loadBotCode(context);

            if (jsCode == null || jsCode.trim().isEmpty()) {
                Log.e(TAG, "Bot code not found or empty");
                if (BotLogCapture.isEnabled()) {
                    BotLogCapture.addLog("error", "Bot code not found or empty");
                }
                callback.onFailure("Bot code not found");
                return;
            }

            if (BotLogCapture.isEnabled()) {
                BotLogCapture.addLog("info", String.format("Bot code loaded (%d bytes)", jsCode.length()));
            }

            // Validar código
            if (!BotValidator.validate(jsCode)) {
                Log.e(TAG, "Bot code validation failed");
                if (BotLogCapture.isEnabled()) {
                    BotLogCapture.addLog("error", "Bot code validation failed");
                }
                callback.onFailure("Bot validation failed");
                return;
            }

            if (BotLogCapture.isEnabled()) {
                BotLogCapture.addLog("info", "Bot code validated successfully");
            }

            // Ejecutar bot
            BotJsEngine engine = new BotJsEngine(context);
            engine.initialize();
            try {
                if (BotLogCapture.isEnabled()) {
                    BotLogCapture.addLog("info", "Executing bot script...");
                }

                String responseJson = engine.executeBot(jsCode, notificationData);

                if (BotLogCapture.isEnabled()) {
                    BotLogCapture.addLog("info", "Bot execution completed, parsing response...");
                }

                // Parsear respuesta
                JsonObject responseObj = gson.fromJson(responseJson, JsonObject.class);
                if (responseObj == null) {
                    throw new IllegalStateException("Bot returned empty response");
                }
                JsonElement actionElement = responseObj.get("action");
                if (actionElement == null || actionElement.isJsonNull()
                        || !actionElement.isJsonPrimitive()) {
                    callback.onFailure("Bot response missing action");
                    return;
                }
                String action = actionElement.getAsString();

                if (BotLogCapture.isEnabled()) {
                    BotLogCapture.addLog("info", String.format("Bot returned action: %s", action));
                }

                dispatchAction(action, responseObj, callback);
            } finally {
                engine.cleanup();
            }

        } catch (BotExecutionException e) {
            Log.e(TAG, "Bot execution failed", e);
            if (BotLogCapture.isEnabled()) {
                String errorDetails = String.format("Bot execution failed: %s",
                        e.getDetailedMessage() != null ? e.getDetailedMessage() : e.getMessage());
                BotLogCapture.addLog("error", errorDetails);
            }
            callback.onFailure("Bot execution error: " + e.getMessage());
        } catch (Exception e) {
            Log.e(TAG, "Bot execution failed", e);
            if (BotLogCapture.isEnabled()) {
                BotLogCapture.addLog("error", String.format("Unexpected error: %s", e.getMessage()));
            }
            callback.onFailure("Bot execution error: " + e.getMessage());
        }
    }

    /**
     * Clave estable de chat/remitente para ordenar ejecuciones. Usa packageName + título
     * resuelto por NotificationUtils.getTitle, con fallback a la key de la notificación.
     */
    static String chatKey(@NonNull NotificationData notificationData) {
        StatusBarNotification sbn = notificationData.getStatusBarNotification();
        if (sbn == null) {
            return "unknown";
        }
        String packageName = sbn.getPackageName() != null ? sbn.getPackageName() : "";
        String title = null;
        if (sbn.getNotification() != null && sbn.getNotification().extras != null) {
            title = NotificationUtils.getTitle(sbn);
        }
        if (title != null && !title.trim().isEmpty()) {
            return packageName + "|" + title;
        }
        String key = sbn.getKey();
        if (key != null && !key.trim().isEmpty()) {
            return packageName + "|" + key;
        }
        return packageName + "|" + sbn.getId() + "|" + sbn.getTag();
    }

    /**
     * Traduce la acción devuelta por el bot al callback. KEEP/DISMISS/SNOOZE y REPLY sin
     * texto útil se reportan como skip (no disparan fallback). Una acción desconocida o
     * un REPLY con replyText inválido son fallas reales (onFailure).
     */
    static void dispatchAction(String action, JsonObject responseObj, ReplyCallback callback) {
        if (action == null) {
            Log.e(TAG, "Bot response missing action");
            callback.onFailure("Bot response missing action");
            return;
        }
        switch (action) {
            case "REPLY":
                JsonElement replyElement = responseObj != null ? responseObj.get("replyText") : null;
                if (replyElement == null || replyElement.isJsonNull()) {
                    Log.w(TAG, "REPLY action without replyText; skipping without fallback");
                    if (BotLogCapture.isEnabled()) {
                        BotLogCapture.addLog("info", "REPLY action missing replyText - skipped");
                    }
                    callback.onSkip();
                    return;
                }
                if (!replyElement.isJsonPrimitive()) {
                    Log.e(TAG, "REPLY action with invalid replyText");
                    if (BotLogCapture.isEnabled()) {
                        BotLogCapture.addLog("error", "REPLY action with invalid replyText field");
                    }
                    callback.onFailure("Bot response invalid replyText");
                    return;
                }
                String replyText = replyElement.getAsString();
                if (replyText.trim().isEmpty()) {
                    Log.w(TAG, "REPLY action with empty replyText; skipping without fallback");
                    if (BotLogCapture.isEnabled()) {
                        BotLogCapture.addLog("info", "REPLY action with empty replyText - skipped");
                    }
                    callback.onSkip();
                    return;
                }

                if (BotLogCapture.isEnabled()) {
                    BotLogCapture.addLog("info", String.format("Sending reply: %s", replyText));
                }

                callback.onSuccess(replyText);
                break;

            case "DISMISS":
                if (BotLogCapture.isEnabled()) {
                    BotLogCapture.addLog("info", "Bot requested DISMISS - no reply sent");
                }
                callback.onSkip();
                break;

            case "KEEP":
                if (BotLogCapture.isEnabled()) {
                    BotLogCapture.addLog("info", "Bot requested KEEP - no reply sent");
                }
                callback.onSkip();
                break;

            case "SNOOZE":
                if (BotLogCapture.isEnabled()) {
                    BotLogCapture.addLog("info", "Bot requested SNOOZE - no reply sent");
                }
                callback.onSkip();
                break;

            default:
                Log.e(TAG, "Unknown bot action: " + action);
                if (BotLogCapture.isEnabled()) {
                    BotLogCapture.addLog("error", String.format("Unknown bot action: %s", action));
                }
                callback.onFailure("Unknown action: " + action);
        }
    }

    /**
     * Carga el código del bot desde el almacenamiento interno
     */
    private String loadBotCode(Context context) {
        try {
            File botsDir = new File(context.getFilesDir(), "bots");
            File botFile = new File(botsDir, BOT_FILE_NAME);
            
            if (!botFile.exists()) {
                Log.w(TAG, "Bot file not found: " + botFile.getAbsolutePath());
                return null;
            }

            StringBuilder sb = new StringBuilder();
            try (FileReader reader = new FileReader(botFile)) {
                char[] buffer = new char[8192];
                int charsRead;
                while ((charsRead = reader.read(buffer)) != -1) {
                    sb.append(buffer, 0, charsRead);
                }
            }
            
            return sb.toString();
            
        } catch (IOException e) {
            Log.e(TAG, "Error loading bot code", e);
            return null;
        }
    }
}

