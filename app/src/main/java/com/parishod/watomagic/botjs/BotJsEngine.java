package com.parishod.watomagic.botjs;

import android.app.Notification;
import android.content.Context;
import android.os.Process;
import android.os.UserHandle;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import com.parishod.watomagic.replyproviders.model.AttachmentInfo;
import com.parishod.watomagic.replyproviders.model.NotificationData;
import com.parishod.watomagic.model.preferences.PreferencesManager;
import com.parishod.watomagic.model.utils.NotificationUtils;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.mozilla.javascript.ClassShutter;
import org.mozilla.javascript.Function;
import org.mozilla.javascript.NativeJSON;
import org.mozilla.javascript.NativeObject;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ScriptableObject;
import org.mozilla.javascript.ScriptRuntime;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.Map;

/**
 * Motor JavaScript usando Rhino para ejecutar bots.
 *
 * Rhino proporciona:
 * - Interoperabilidad completa Java↔JavaScript
 * - API estándar JSR-223 de Java
 * - Tamaño pequeño (~1.5 MB)
 * - 100% Java (sin binarios nativos)
 *
 * <p>El sandbox combina tres capas: un scope creado con
 * {@code initSafeStandardObjects()} (sin {@code Packages}/{@code java}/{@code javax}),
 * un {@link ClassShutter} que veta cualquier clase Java y un observador de instrucciones
 * que aborta la ejecución al vencer el deadline.</p>
 */
public class BotJsEngine {

    private static final String TAG = "BotJsEngine";
    private static final int EXECUTION_TIMEOUT_MS = 20_000;
    /** Margen para que el observador corte antes del timeout duro del executor. */
    private static final long INSTRUCTION_DEADLINE_MS = EXECUTION_TIMEOUT_MS - 500L;
    private static final int INSTRUCTION_OBSERVER_THRESHOLD = 1_000;
    private static final int MAX_INTERPRETER_STACK_DEPTH = 100;

    /**
     * Veta toda clase Java. La API de Android se expone como funciones JS, así que ningún
     * bot legítimo necesita acceso a clases del host.
     */
    private static final ClassShutter DENY_ALL_CLASSES = className -> false;

    /**
     * Globals de LiveConnect que {@code initSafeStandardObjects()} no instala, pero que se
     * eliminan igualmente por si Rhino cambia de comportamiento entre versiones.
     */
    private static final String[] BLOCKED_GLOBALS = {
            "Packages", "java", "javax", "javafx", "org", "com", "edu", "net",
            "getClass", "getClassLoader", "forName", "loadClass", "defineClass",
            "importClass", "importPackage", "JavaAdapter", "JavaImporter", "Continuation"
    };

    private final Context context;
    private final BotAndroidAPI androidAPI;
    private AttachmentExtractor attachmentExtractor;
    private WhatsAppMediaResolver whatsAppMediaResolver;
    private java.util.List<com.parishod.watomagic.replyproviders.model.AttachmentInfo> currentAttachments;

    public BotJsEngine(@NonNull Context context) {
        this.context = context.getApplicationContext();
        this.androidAPI = new BotAndroidAPI(this.context);
    }

    public void initialize() {
        // No-op: Context is now created per-execution thread
        // This method is kept for API compatibility
        Log.i(TAG, "BotJsEngine ready (Context will be created per execution)");
    }

    public String executeBot(@NonNull String jsCode,
                             @NonNull NotificationData notificationData)
            throws BotExecutionException {
        Callable<String> task = () -> {
            // Context created per execution thread, with its own instruction watchdog.
            DeadlineContextFactory factory = new DeadlineContextFactory(
                    System.currentTimeMillis() + INSTRUCTION_DEADLINE_MS);
            org.mozilla.javascript.Context rhinoContext = factory.enterContext();
            try {
                // Sandbox primero: el script nunca se evalúa sin ClassShutter ni sin límites.
                Scriptable scope = createSandboxedScope(rhinoContext);

                // Initialize attachment extractor and store attachments from notification
                attachmentExtractor = new AttachmentExtractor(context);
                whatsAppMediaResolver = new WhatsAppMediaResolver(context);
                currentAttachments = notificationData.getAttachments();
                androidAPI.setCurrentAttachments(currentAttachments);

                // Inyectar API de Android en este scope
                injectAndroidAPIs(rhinoContext, scope);

                // Evaluar el código del bot (define la función processNotification)
                rhinoContext.evaluateString(scope, jsCode, "bot.js", 1, null);

                // Verificar que processNotification existe
                Object processNotifObj = scope.get("processNotification", scope);
                if (!(processNotifObj instanceof Function)) {
                    throw new BotExecutionException(
                        "Bot must export processNotification function",
                        "processNotification not found or not a function",
                        ""
                    );
                }

                // Convertir NotificationData a objeto JavaScript
                String notificationJson = BotNotificationMapper.toJson(notificationData);
                Object notificationObj = NativeJSON.parse(rhinoContext, scope, notificationJson,
                    (cx, sc, thisObj, args) -> args[1]);

                // Llamar a processNotification con el objeto de notificación
                Function processNotification = (Function) processNotifObj;
                Object result = processNotification.call(rhinoContext, scope, scope,
                    new Object[]{notificationObj});

                // Convertir resultado a JSON
                if (result instanceof NativeObject) {
                    return (String) NativeJSON.stringify(rhinoContext, scope, result, null, null);
                } else {
                    return org.mozilla.javascript.Context.toString(result);
                }

            } catch (ScriptTimeoutError e) {
                throw new BotExecutionException(
                        "Bot execution timed out",
                        e.getMessage() != null ? e.getMessage() : "Instruction deadline reached",
                        Log.getStackTraceString(e)
                );
            } catch (Exception e) {
                String errorMessage = e.getMessage() != null ? e.getMessage() : "Unknown error";
                throw new BotExecutionException(
                        "Bot execution failed",
                        errorMessage,
                        Log.getStackTraceString(e)
                );
            } finally {
                // Always exit Context on the execution thread
                org.mozilla.javascript.Context.exit();
            }
        };

        try {
            return TimeoutExecutor.executeWithTimeout(task, EXECUTION_TIMEOUT_MS);
        } catch (TimeoutException e) {
            throw new BotExecutionException("Bot execution timed out",
                    e.getMessage(), "");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof BotExecutionException) {
                throw (BotExecutionException) e.getCause();
            }
            throw new BotExecutionException("Bot execution failed",
                    e.getMessage(), Log.getStackTraceString(e));
        }
    }

    /**
     * Creates a sandboxed global scope: Rhino safe standard objects (no LiveConnect
     * importer), ES6 language level, a class shutter that denies every Java class and the
     * instruction observer that bounds {@code while(true)} loops.
     *
     * <p>Must be called once per {@link org.mozilla.javascript.Context}: Rhino rejects a
     * second {@link org.mozilla.javascript.Context#setClassShutter} call.</p>
     */
    @NonNull
    @VisibleForTesting
    static Scriptable createSandboxedScope(@NonNull org.mozilla.javascript.Context rhinoContext) {
        // Modo interpretado: obligatorio para el contador de instrucciones.
        rhinoContext.setOptimizationLevel(-1);
        rhinoContext.setLanguageVersion(org.mozilla.javascript.Context.VERSION_ES6);
        rhinoContext.setMaximumInterpreterStackDepth(MAX_INTERPRETER_STACK_DEPTH);
        rhinoContext.setInstructionObserverThreshold(INSTRUCTION_OBSERVER_THRESHOLD);
        rhinoContext.setClassShutter(DENY_ALL_CLASSES);

        // initSafeStandardObjects no instala Packages/java/javax/getClass/importPackage.
        Scriptable scope = rhinoContext.initSafeStandardObjects();
        removeBlockedGlobals(scope);
        return scope;
    }

    private static void removeBlockedGlobals(@NonNull Scriptable scope) {
        for (String name : BLOCKED_GLOBALS) {
            try {
                if (scope.has(name, scope)) {
                    ScriptableObject.deleteProperty(scope, name);
                    Log.w(TAG, "Removed sandbox global: " + name);
                }
            } catch (RuntimeException e) {
                Log.w(TAG, "Could not remove sandbox global " + name, e);
            }
        }
    }

    /**
     * Evaluates a script with the same sandbox and instruction deadline used by
     * {@link #executeBot}. Exists so tests can prove the sandbox and the timeout without a
     * full notification.
     */
    @Nullable
    @VisibleForTesting
    static Object evaluateSandboxed(@NonNull String source, long budgetMs) {
        DeadlineContextFactory factory =
                new DeadlineContextFactory(System.currentTimeMillis() + budgetMs);
        org.mozilla.javascript.Context rhinoContext = factory.enterContext();
        try {
            Scriptable scope = createSandboxedScope(rhinoContext);
            return rhinoContext.evaluateString(scope, source, "sandbox-test.js", 1, null);
        } finally {
            org.mozilla.javascript.Context.exit();
        }
    }

    /** Error lanzado desde el observador de instrucciones; corta el script en curso. */
    @VisibleForTesting
    static final class ScriptTimeoutError extends Error {
        ScriptTimeoutError(@NonNull String message) {
            super(message);
        }
    }

    /**
     * ContextFactory que revisa el deadline cada {@link #INSTRUCTION_OBSERVER_THRESHOLD}
     * instrucciones interpretadas. Sin esto el {@code while(true)} de un bot sobrevivía al
     * timeout del executor.
     */
    @VisibleForTesting
    static final class DeadlineContextFactory extends org.mozilla.javascript.ContextFactory {

        private final long deadlineMs;

        DeadlineContextFactory(long deadlineMs) {
            this.deadlineMs = deadlineMs;
        }

        @Override
        protected void observeInstructionCount(org.mozilla.javascript.Context cx, int instructionCount) {
            if (Thread.currentThread().isInterrupted()) {
                throw new ScriptTimeoutError("Bot execution was cancelled");
            }
            if (System.currentTimeMillis() > deadlineMs) {
                throw new ScriptTimeoutError("Bot execution exceeded the "
                        + "instruction deadline");
            }
        }
    }

    public void cleanup() {
        // No-op: Context is now created per-execution and cleaned up automatically
        // This method is kept for API compatibility
    }

    private void injectAndroidAPIs(org.mozilla.javascript.Context rhinoContext, Scriptable scope) {
        try {
            String envText = PreferencesManager.getPreferencesInstance(context).getBotJsEnvVars();
            final Map<String, String> envVars = BotEnvParser.parse(envText);

            // Crear un ScriptableObject personalizado que expone los métodos de BotAndroidAPI
            ScriptableObject androidObject = new ScriptableObject() {
                @Override
                public String getClassName() {
                    return "Android";
                }

                @Override
                public Object get(String name, Scriptable start) {
                    // Exponer métodos como funciones usando BaseFunction
                    if ("log".equals(name)) {
                        return new org.mozilla.javascript.BaseFunction() {
                            @Override
                            public Object call(org.mozilla.javascript.Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
                                if (args.length < 2) {
                                    throw ScriptRuntime.constructError("TypeError", "log requires 2 arguments: level and message");
                                }
                                String level = org.mozilla.javascript.Context.toString(args[0]);
                                String message = org.mozilla.javascript.Context.toString(args[1]);
                                androidAPI.log(level, message);
                                return org.mozilla.javascript.Context.getUndefinedValue();
                            }
                        };
                    } else if ("storageGet".equals(name)) {
                        return new org.mozilla.javascript.BaseFunction() {
                            @Override
                            public Object call(org.mozilla.javascript.Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
                                if (args.length == 0 || args[0] == null) {
                                    return null;
                                }
                                String key = org.mozilla.javascript.Context.toString(args[0]);
                                String value = androidAPI.storageGet(key);
                                return value != null ? value : null;
                            }
                        };
                    } else if ("storageSet".equals(name)) {
                        return new org.mozilla.javascript.BaseFunction() {
                            @Override
                            public Object call(org.mozilla.javascript.Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
                                if (args.length < 2) {
                                    throw ScriptRuntime.constructError("TypeError", "storageSet requires 2 arguments: key and value");
                                }
                                String key = org.mozilla.javascript.Context.toString(args[0]);
                                String value = org.mozilla.javascript.Context.toString(args[1]);
                                androidAPI.storageSet(key, value);
                                return org.mozilla.javascript.Context.getUndefinedValue();
                            }
                        };
                    } else if ("storageRemove".equals(name)) {
                        return new org.mozilla.javascript.BaseFunction() {
                            @Override
                            public Object call(org.mozilla.javascript.Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
                                if (args.length == 0 || args[0] == null) {
                                    return org.mozilla.javascript.Context.getUndefinedValue();
                                }
                                String key = org.mozilla.javascript.Context.toString(args[0]);
                                androidAPI.storageRemove(key);
                                return org.mozilla.javascript.Context.getUndefinedValue();
                            }
                        };
                    } else if ("storageKeys".equals(name)) {
                        return new org.mozilla.javascript.BaseFunction() {
                            @Override
                            public Object call(org.mozilla.javascript.Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
                                String[] keys = androidAPI.storageKeys();
                                // Convertir array Java a array JavaScript
                                return cx.newArray(scope, keys);
                            }
                        };
                    } else if ("httpRequest".equals(name)) {
                        // Wrapper personalizado para httpRequest que convierte objetos JS a JSON
                        return new org.mozilla.javascript.BaseFunction() {
                            @Override
                            public Object call(org.mozilla.javascript.Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
                                try {
                                    // Convertir argumento a JSON string si es un objeto
                                    String optionsJson;
                                    if (args.length == 0 || args[0] == null) {
                                        throw ScriptRuntime.constructError("TypeError", "httpRequest requires an options object");
                                    }
                                    
                                    if (args[0] instanceof NativeObject || args[0] instanceof Scriptable) {
                                        // Es un objeto JavaScript, convertirlo a JSON
                                        optionsJson = (String) NativeJSON.stringify(cx, scope, args[0], null, null);
                                    } else {
                                        // Ya es un string
                                        optionsJson = org.mozilla.javascript.Context.toString(args[0]);
                                    }
                                    
                                    // Llamar al método Java
                                    return androidAPI.httpRequest(optionsJson);
                                } catch (java.io.IOException e) {
                                    throw ScriptRuntime.constructError("Error", "HTTP request failed: " + e.getMessage());
                                } catch (Exception e) {
                                    throw ScriptRuntime.constructError("Error", "httpRequest error: " + e.getMessage());
                                }
                            }
                        };
                    } else if ("getCurrentTime".equals(name)) {
                        return new org.mozilla.javascript.BaseFunction() {
                            @Override
                            public Object call(org.mozilla.javascript.Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
                                return androidAPI.getCurrentTime();
                            }
                        };
                    } else if ("getAppName".equals(name)) {
                        return new org.mozilla.javascript.BaseFunction() {
                            @Override
                            public Object call(org.mozilla.javascript.Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
                                if (args.length == 0 || args[0] == null) {
                                    throw ScriptRuntime.constructError("TypeError", "getAppName requires a package name");
                                }
                                String packageName = org.mozilla.javascript.Context.toString(args[0]);
                                return androidAPI.getAppName(packageName);
                            }
                        };
                    } else if ("getenv".equals(name)) {
                        return new org.mozilla.javascript.BaseFunction() {
                            @Override
                            public Object call(org.mozilla.javascript.Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
                                if (args.length == 0 || args[0] == null) {
                                    return null;
                                }
                                String key = org.mozilla.javascript.Context.toString(args[0]);
                                String value = envVars.get(key);
                                return value != null ? value : null;
                            }
                        };
                    } else if ("getAttachmentPath".equals(name)) {
                        return new org.mozilla.javascript.BaseFunction() {
                            @Override
                            public Object call(org.mozilla.javascript.Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
                                if (args.length == 0 || args[0] == null) {
                                    return null;
                                }
                                String attachmentId = org.mozilla.javascript.Context.toString(args[0]);
                                String path = androidAPI.getAttachmentPath(attachmentExtractor, attachmentId);
                                return path != null ? path : null;
                            }
                        };
                    } else if ("readAttachmentAsBase64".equals(name)) {
                        return new org.mozilla.javascript.BaseFunction() {
                            @Override
                            public Object call(org.mozilla.javascript.Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
                                if (args.length == 0 || args[0] == null) {
                                    return null;
                                }
                                String attachmentId = org.mozilla.javascript.Context.toString(args[0]);
                                String base64 = androidAPI.readAttachmentAsBase64(attachmentExtractor, attachmentId);
                                return base64 != null ? base64 : null;
                            }
                        };
                    } else if ("getAttachmentThumbnail".equals(name)) {
                        return new org.mozilla.javascript.BaseFunction() {
                            @Override
                            public Object call(org.mozilla.javascript.Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
                                if (args.length == 0 || args[0] == null) {
                                    return null;
                                }
                                String attachmentId = org.mozilla.javascript.Context.toString(args[0]);
                                // Find attachment by ID
                                for (com.parishod.watomagic.replyproviders.model.AttachmentInfo att : currentAttachments) {
                                    if (att.getId().equals(attachmentId)) {
                                        String thumbnail = androidAPI.getAttachmentThumbnail(att);
                                        return thumbnail != null ? thumbnail : null;
                                    }
                                }
                                return null;
                            }
                        };
                    } else if ("readLatestWhatsAppImage".equals(name)) {
                        return new org.mozilla.javascript.BaseFunction() {
                            @Override
                            public Object call(org.mozilla.javascript.Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
                                if (args.length == 0 || args[0] == null) {
                                    return null;
                                }
                                double timestamp = org.mozilla.javascript.Context.toNumber(args[0]);
                                String base64 = androidAPI.readLatestWhatsAppImage(
                                        whatsAppMediaResolver, (long) timestamp);
                                return base64 != null ? base64 : null;
                            }
                        };
                    } else if ("getAttachmentInfo".equals(name)) {
                        return new org.mozilla.javascript.BaseFunction() {
                            @Override
                            public Object call(org.mozilla.javascript.Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
                                if (args.length == 0 || args[0] == null) {
                                    return null;
                                }
                                String attachmentId = org.mozilla.javascript.Context.toString(args[0]);
                                String info = androidAPI.getAttachmentInfo(attachmentExtractor, attachmentId);
                                return info != null ? info : null;
                            }
                        };
                    } else if ("listAttachments".equals(name)) {
                        return new org.mozilla.javascript.BaseFunction() {
                            @Override
                            public Object call(org.mozilla.javascript.Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
                                return androidAPI.listAttachments(attachmentExtractor);
                            }
                        };
                    } else if ("getWhatsAppStorageInfo".equals(name)) {
                        return new org.mozilla.javascript.BaseFunction() {
                            @Override
                            public Object call(org.mozilla.javascript.Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
                                return androidAPI.getWhatsAppStorageInfo(context);
                            }
                        };
                    } else if ("validateWhatsAppMediaAccess".equals(name)) {
                        return new org.mozilla.javascript.BaseFunction() {
                            @Override
                            public Object call(org.mozilla.javascript.Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
                                return androidAPI.validateWhatsAppMediaAccess(whatsAppMediaResolver);
                            }
                        };
                    } else if ("readLatestWhatsAppMedia".equals(name)) {
                        return new org.mozilla.javascript.BaseFunction() {
                            @Override
                            public Object call(org.mozilla.javascript.Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
                                if (args.length == 0 || args[0] == null) {
                                    return null;
                                }
                                double timestamp = org.mozilla.javascript.Context.toNumber(args[0]);
                                String kind = optionalString(args, 1);
                                String base64 = androidAPI.readLatestWhatsAppMedia(
                                        whatsAppMediaResolver, (long) timestamp, kind);
                                return base64 != null ? base64 : null;
                            }
                        };
                    } else if ("readLatestWhatsAppMediaInfo".equals(name)) {
                        return new org.mozilla.javascript.BaseFunction() {
                            @Override
                            public Object call(org.mozilla.javascript.Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
                                if (args.length == 0 || args[0] == null) {
                                    return null;
                                }
                                double timestamp = org.mozilla.javascript.Context.toNumber(args[0]);
                                String kind = optionalString(args, 1);
                                String info = androidAPI.readLatestWhatsAppMediaInfo(
                                        whatsAppMediaResolver, (long) timestamp, kind);
                                return info != null ? info : null;
                            }
                        };
                    } else if ("uploadAttachment".equals(name)) {
                        return new org.mozilla.javascript.BaseFunction() {
                            @Override
                            public Object call(org.mozilla.javascript.Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
                                if (args.length < 2 || args[0] == null || args[1] == null) {
                                    throw ScriptRuntime.constructError("TypeError",
                                            "uploadAttachment requires url and attachment id");
                                }
                                String url = org.mozilla.javascript.Context.toString(args[0]);
                                String attachmentId = org.mozilla.javascript.Context.toString(args[1]);
                                String field = optionalString(args, 2);
                                String headers = null;
                                if (args.length > 3 && args[3] != null
                                        && args[3] != org.mozilla.javascript.Context.getUndefinedValue()) {
                                    if (args[3] instanceof Scriptable) {
                                        headers = (String) NativeJSON.stringify(cx, scope, args[3], null, null);
                                    } else {
                                        headers = org.mozilla.javascript.Context.toString(args[3]);
                                    }
                                }
                                return androidAPI.uploadAttachment(url, attachmentExtractor,
                                        attachmentId, field, headers);
                            }
                        };
                    } else if ("hasWhatsAppMediaAccess".equals(name)) {
                        return new org.mozilla.javascript.BaseFunction() {
                            @Override
                            public Object call(org.mozilla.javascript.Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
                                return androidAPI.hasWhatsAppMediaAccess(whatsAppMediaResolver);
                            }
                        };
                    }
                    return Scriptable.NOT_FOUND;
                }

                @Override
                public boolean has(String name, Scriptable start) {
                    return "log".equals(name) || "storageGet".equals(name) || 
                           "storageSet".equals(name) || "storageRemove".equals(name) ||
                           "storageKeys".equals(name) || "httpRequest".equals(name) ||
                           "getCurrentTime".equals(name) || "getAppName".equals(name) ||
                           "getenv".equals(name) ||
                           "getAttachmentPath".equals(name) || "readAttachmentAsBase64".equals(name) ||
                           "getAttachmentThumbnail".equals(name) || "readLatestWhatsAppImage".equals(name) ||
                           "getAttachmentInfo".equals(name) || "listAttachments".equals(name) ||
                           "getWhatsAppStorageInfo".equals(name) || "validateWhatsAppMediaAccess".equals(name) ||
                           "readLatestWhatsAppMedia".equals(name) || "readLatestWhatsAppMediaInfo".equals(name) ||
                           "uploadAttachment".equals(name) ||
                           "hasWhatsAppMediaAccess".equals(name);
                }

                @Override
                public Object[] getIds() {
                    return new Object[]{"log", "storageGet", "storageSet", "storageRemove",
                                      "storageKeys", "httpRequest", "getCurrentTime", "getAppName",
                                      "getenv",
                                      "getAttachmentPath", "readAttachmentAsBase64", "getAttachmentThumbnail",
                                      "readLatestWhatsAppImage", "hasWhatsAppMediaAccess",
                                      "getAttachmentInfo", "listAttachments", "getWhatsAppStorageInfo",
                                      "validateWhatsAppMediaAccess", "readLatestWhatsAppMedia",
                                      "readLatestWhatsAppMediaInfo", "uploadAttachment"};
                }
            };

            // Establecer el prototipo y el scope
            androidObject.setPrototype(ScriptableObject.getObjectPrototype(scope));
            androidObject.setParentScope(scope);

            // Inyectar el objeto Android en el scope global
            ScriptableObject.putProperty(scope, "Android", androidObject);

            // Crear e inyectar localStorage wrapper que usa Android.storage* internamente
            injectLocalStorage(rhinoContext, scope);

            Log.i(TAG, "Android APIs injected successfully via Rhino");
            Log.i(TAG, "Available APIs: log, storageGet, storageSet, storageRemove, " +
                      "storageKeys, httpRequest, getCurrentTime, getAppName, getenv, " +
                      "getAttachmentPath, readAttachmentAsBase64, getAttachmentThumbnail, " +
                      "readLatestWhatsAppImage, hasWhatsAppMediaAccess, getAttachmentInfo, " +
                      "listAttachments, getWhatsAppStorageInfo, validateWhatsAppMediaAccess, " +
                      "readLatestWhatsAppMedia, readLatestWhatsAppMediaInfo, uploadAttachment");
            Log.i(TAG, "localStorage API available (wraps Android.storage*)");

        } catch (Exception e) {
            Log.e(TAG, "Failed to inject Android APIs", e);
            throw new RuntimeException("Android API injection failed: " + e.getMessage(), e);
        }
    }

    /**
     * Inyecta un objeto localStorage global que usa Android.storage* internamente.
     * Proporciona la API estándar de localStorage (getItem, setItem, removeItem, clear, key, length).
     */
    private void injectLocalStorage(org.mozilla.javascript.Context rhinoContext, Scriptable scope) {
        // Crear funciones una vez para reutilizarlas (comportamiento estándar de localStorage)
        final org.mozilla.javascript.BaseFunction getItemFunc = new org.mozilla.javascript.BaseFunction() {
            @Override
            public Object call(org.mozilla.javascript.Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
                if (args.length == 0 || args[0] == null) {
                    return null;
                }
                String key = org.mozilla.javascript.Context.toString(args[0]);
                String value = androidAPI.storageGet(key);
                return value != null ? value : null;
            }
        };
        
        final org.mozilla.javascript.BaseFunction setItemFunc = new org.mozilla.javascript.BaseFunction() {
            @Override
            public Object call(org.mozilla.javascript.Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
                if (args.length < 2) {
                    throw ScriptRuntime.constructError("TypeError", "Failed to execute 'setItem' on 'Storage': 2 arguments required");
                }
                // Validar que key no sea null/undefined
                if (args[0] == null || args[0] == org.mozilla.javascript.Context.getUndefinedValue()) {
                    throw ScriptRuntime.constructError("TypeError", "Failed to execute 'setItem' on 'Storage': key cannot be null or undefined");
                }
                String key = org.mozilla.javascript.Context.toString(args[0]);
                // value puede ser null/undefined (se convierte a string "null" o "undefined")
                String value = args[1] == null || args[1] == org.mozilla.javascript.Context.getUndefinedValue()
                    ? "null"
                    : org.mozilla.javascript.Context.toString(args[1]);
                androidAPI.storageSet(key, value);
                return org.mozilla.javascript.Context.getUndefinedValue();
            }
        };
        
        final org.mozilla.javascript.BaseFunction removeItemFunc = new org.mozilla.javascript.BaseFunction() {
            @Override
            public Object call(org.mozilla.javascript.Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
                if (args.length == 0 || args[0] == null) {
                    return org.mozilla.javascript.Context.getUndefinedValue();
                }
                String key = org.mozilla.javascript.Context.toString(args[0]);
                androidAPI.storageRemove(key);
                return org.mozilla.javascript.Context.getUndefinedValue();
            }
        };
        
        final org.mozilla.javascript.BaseFunction clearFunc = new org.mozilla.javascript.BaseFunction() {
            @Override
            public Object call(org.mozilla.javascript.Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
                String[] keys = androidAPI.storageKeys();
                for (String key : keys) {
                    androidAPI.storageRemove(key);
                }
                return org.mozilla.javascript.Context.getUndefinedValue();
            }
        };
        
        final org.mozilla.javascript.BaseFunction keyFunc = new org.mozilla.javascript.BaseFunction() {
            @Override
            public Object call(org.mozilla.javascript.Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
                if (args.length == 0 || args[0] == null || args[0] == org.mozilla.javascript.Context.getUndefinedValue()) {
                    return null;
                }
                // Validar que el argumento sea un número válido
                double numValue = org.mozilla.javascript.Context.toNumber(args[0]);
                if (Double.isNaN(numValue) || Double.isInfinite(numValue)) {
                    return null;
                }
                int index = (int) numValue;
                String[] keys = androidAPI.storageKeys();
                if (index < 0 || index >= keys.length) {
                    return null;
                }
                return keys[index];
            }
        };
        
        // Crear un ScriptableObject personalizado que implementa la API de localStorage
        ScriptableObject localStorage = new ScriptableObject() {
            @Override
            public String getClassName() {
                return "Storage";
            }

            @Override
            public Object get(String name, Scriptable start) {
                // Propiedad length: calculada dinámicamente
                if ("length".equals(name)) {
                    return androidAPI.storageKeys().length;
                }
                
                // Métodos: retornar las funciones reutilizables
                if ("getItem".equals(name)) {
                    return getItemFunc;
                }
                if ("setItem".equals(name)) {
                    return setItemFunc;
                }
                if ("removeItem".equals(name)) {
                    return removeItemFunc;
                }
                if ("clear".equals(name)) {
                    return clearFunc;
                }
                if ("key".equals(name)) {
                    return keyFunc;
                }
                
                // Propiedad no encontrada
                return Scriptable.NOT_FOUND;
            }

            @Override
            public void put(String name, Scriptable start, Object value) {
                // localStorage es de solo lectura: no se pueden agregar/modificar propiedades
                // El comportamiento estándar es que intentar establecer propiedades no hace nada
                // (no lanza error, simplemente ignora)
                // Esto permite que el código JavaScript intente establecer propiedades sin fallar
            }

            @Override
            public boolean has(String name, Scriptable start) {
                // Verificar si la propiedad existe
                return "length".equals(name) || "getItem".equals(name) || "setItem".equals(name) ||
                       "removeItem".equals(name) || "clear".equals(name) || "key".equals(name);
            }

            @Override
            public Object[] getIds() {
                // Retornar todas las propiedades disponibles
                return new Object[]{"length", "getItem", "setItem", "removeItem", "clear", "key"};
            }

            @Override
            public void delete(String name) {
                // localStorage no permite eliminar propiedades
                throw ScriptRuntime.constructError("TypeError", "Cannot delete property '" + name + "' on Storage object");
            }
        };

        // Inyectar localStorage como objeto global
        ScriptableObject.putProperty(scope, "localStorage", localStorage);
    }


    /**
     * Convierte un argumento opcional de Rhino a String, tratando null/undefined como ausente.
     */
    @androidx.annotation.Nullable
    private static String optionalString(Object[] args, int index) {
        if (args.length <= index || args[index] == null
                || args[index] == org.mozilla.javascript.Context.getUndefinedValue()) {
            return null;
        }
        return org.mozilla.javascript.Context.toString(args[index]);
    }


    /**
     * Utilidad interna para mapear NotificationData a JSON.
     *
     * <p>Construye el objeto con {@link JSONObject}, que escapa comillas, barras y
     * caracteres de control (incluidos {@code \t}, {@code \b}, {@code \f} y todo
     * {@code < 0x20}).</p>
     */
    static final class BotNotificationMapper {
        private BotNotificationMapper() {
        }

        @NonNull
        static String toJson(@NonNull NotificationData data) {
            try {
                StatusBarNotification notification = data.getStatusBarNotification();
                JSONObject json = new JSONObject();
                String title = notificationTitle(notification);
                String body = notificationBody(notification);
                long timestamp = notificationTimestamp(notification);
                UserHandle notificationUser = notification.getUser();
                UserHandle currentUser = Process.myUserHandle();
                int userId = notification.getUserId();
                boolean isWorkProfile = notificationUser != null
                        && currentUser != null
                        && !isSameUser(notificationUser, currentUser);
                json.put("id", buildEventId(notification, userId, timestamp, title, body));
                json.put("appPackage", notification.getPackageName());
                json.put("title", title);
                json.put("body", body);
                json.put("timestamp", timestamp);
                json.put("isGroup", data.isGroup());
                json.put("isMediaPlaceholder", data.isMediaPlaceholder());
                json.put("userId", userId);
                json.put("isWorkProfile", isWorkProfile);

                JSONArray attachments = new JSONArray();
                for (AttachmentInfo attachment : data.getAttachments()) {
                    attachments.put(AttachmentJson.toJson(attachment));
                }
                json.put("attachments", attachments);
                return json.toString();
            } catch (JSONException e) {
                // Literal keys with non-null values: unreachable in practice.
                throw new IllegalStateException("Could not serialize notification", e);
            }
        }

        /**
         * Formato de event_id: {@code "wm1-" + SHA-256 hex (UTF-8)} de
         * {@code packageName \0 key \0 userId \0 timestamp \0 title \0 body}.
         * {@code key} usa {@code sbn.getKey()} o el fallback {@code id|tag}. El mismo
         * valor estable viaja al webhook y al upload de media vía {@code notification.id}.
         */
        @NonNull
        private static String buildEventId(@NonNull StatusBarNotification notification,
                                           int userId, long timestamp,
                                           @NonNull String title, @NonNull String body) {
            String packageName = safeString(notification.getPackageName());
            String key = notification.getKey();
            if (key == null || key.isEmpty()) {
                key = notification.getId() + "|" + safeString(notification.getTag());
            }
            String canonical = "wm1\u0000" + packageName + "\u0000" + key + "\u0000"
                    + userId + "\u0000" + timestamp + "\u0000" + title + "\u0000" + body;
            try {
                byte[] digest = MessageDigest.getInstance("SHA-256")
                        .digest(canonical.getBytes(StandardCharsets.UTF_8));
                StringBuilder hex = new StringBuilder(digest.length * 2);
                for (byte b : digest) {
                    hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                    hex.append(Character.forDigit(b & 0xF, 16));
                }
                return "wm1-" + hex;
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException("SHA-256 unavailable", e);
            }
        }

        @NonNull
        private static String notificationTitle(@NonNull StatusBarNotification notification) {
            if (notification.getNotification() == null
                    || notification.getNotification().extras == null) {
                return "";
            }
            return safeString(notification.getNotification().extras
                    .getCharSequence("android.title"));
        }

        @NonNull
        private static String notificationBody(@NonNull StatusBarNotification notification) {
            Notification notif = notification.getNotification();
            if (notif == null) {
                return "";
            }
            if (NotificationMessageSelector.hasMessagingStyleMessages(notif)) {
                // Con MessagingStyle el body es el texto del mensaje actual; si no tiene
                // texto queda vacío y nunca se pisa con EXTRA_BIG_TEXT/EXTRA_TEXT viejos.
                CharSequence currentText = NotificationMessageSelector.getCurrentText(notif);
                if (currentText == null) {
                    return "";
                }
                String text = currentText.toString();
                return text.trim().isEmpty() ? "" : text;
            }
            if (notif.extras == null) {
                return "";
            }
            return safeString(NotificationUtils.getNotificationBody(notification));
        }

        private static long notificationTimestamp(@NonNull StatusBarNotification notification) {
            long postTime = notification.getPostTime();
            if (notification.getNotification() == null) {
                return postTime;
            }
            return NotificationMessageSelector.getTimestamp(notification.getNotification(), postTime);
        }

        private static boolean isSameUser(@NonNull UserHandle first,
                                          @NonNull UserHandle second) {
            return first.equals(second);
        }

        @NonNull
        private static String safeString(@Nullable CharSequence value) {
            return value != null ? value.toString() : "";
        }
    }
}
