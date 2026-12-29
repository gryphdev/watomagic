# Arquitectura del sistema BotJS

**Última actualización:** 2026-12-29

**Motor:** Mozilla Rhino 1.7.15 (ES5 + ES6 parcial, sin `async/await`)

## 1. Visión general

```
Notificación entrante
        │
        ▼
NotificationService.sendReply()
        │
        ▼
ReplyProviderFactory
   ├─ StaticReplyProvider
   ├─ OpenAIReplyProvider
   └─ BotJsReplyProvider ──► BotJsEngine (Rhino) ──► bot.js
```

- Cada provider implementa `ReplyProvider.generateReply`.
- `BotJsReplyProvider` serializa `NotificationData` a JSON, ejecuta el bot (serializando por chat con `KeyedSerialExecutor` sobre un pool acotado de 4 hilos) y traduce `BotResponse`; `KEEP`, `DISMISS`, `SNOOZE` y `REPLY` sin texto hacen skip sin fallback.
- En chats directos, las fallas reales de BotJS (timeout, excepción, rate limit, acción desconocida, JSON inválido) usan el fallback seguro configurado (o `bot_fallback_message` si está vacío o es el mensaje legado "Uhm"/"algo fall"); los skip no responden. En grupos no hay fallback: los skip y las fallas quedan en silencio salvo un `REPLY` explícito con texto.

## 2. Módulos principales

| Módulo | Rol |
|--------|-----|
| `replyproviders.*` | Strategy pattern: Static, OpenAI, BotJS |
| `botjs/BotJsEngine` | Runtime Rhino con `ClassShutter`, scope seguro, deadline de instrucciones y timeout duro |
| `botjs/BotAndroidAPI` | APIs expuestas al bot (log, storage, HTTP, adjuntos); cliente OkHttp con timeouts reales |
| `botjs/BotRepository` | Descarga HTTPS, SHA-256, `active-bot.js` |
| `botjs/AttachmentPolicy` | Fuente única de tipos MIME, límites por tipo, extensiones, nombres saneados y tope Base64 |
| `botjs/AttachmentExtractor` | Extrae archivos (imagen, PDF, TXT, audio) de notificaciones entrantes y genera thumbnails |
| `botjs/WhatsAppStorageDiscovery` | Descubre e indexa la estructura SAF (`WhatsApp`/`Business`, `accounts/<n>`, carpetas de medios) |
| `botjs/WhatsAppMediaResolver` | Resuelve el archivo más cercano al timestamp vía SAF cuando hay placeholder |
| `workers/AttachmentCleanupWorker` | Limpieza de la caché cada 6 h (TTL 24 h, tope 200 MB) |
| `workers/BotUpdateWorker` | Auto-update cada 6 h (WorkManager) |
| `activity/botconfig/*` | GUI Material 3 de configuración |

## 3. Flujos clave

### Respuesta a notificación

1. `NotificationService` recibe `StatusBarNotification`.
2. Se construye `NotificationData`: el cuerpo completo se extrae con `NotificationUtils.getNotificationBody` (`EXTRA_BIG_TEXT` → último mensaje de MessagingStyle/`EXTRA_MESSAGES` → `EXTRA_TEXT`, preservando saltos de línea) y se incluyen adjuntos si está habilitado; el mismo cuerpo se usa para dedupe y decider.
3. `ReplyProviderFactory` elige provider según preferencias.
4. `decideReplyAction` resuelve por chat: `SEND` en directos; en grupos `OBSERVE` (Direct Messages Only), `REPLY` (All Messages, solo `REPLY` explícito) o `DROP` (provider no-BotJS sin toggle). El cooldown usa solo `autoReplyDelay` del usuario (sin piso artificial de 10 s); `NotificationDeduplicator` filtra reposts idénticos (misma key y cuerpo en 10 s).
5. `BotJsReplyProvider` encola por chat, valida y ejecuta `active-bot.js` (timeout 20 s).
6. `sendActualReply()` envía texto (preserva multilínea y trunca de forma segura a 2000 caracteres); en chats directos las fallas reales usan el fallback seguro y los skip (`KEEP`/`DISMISS`/`SNOOZE`/`REPLY` sin texto) no responden; en grupos no hay fallback.

### Descarga y auto-update

1. URL HTTPS en `BotConfigActivity` → `BotRepository.downloadBot()`.
2. Validación SHA-256 opcional y almacenamiento con metadata.
3. `BotUpdateWorker` verifica cada 6 h y actualiza si el hash cambia.

### Adjuntos y flujo SAF

1. `NotificationService` construye `NotificationData`; si **Acceso a adjuntos** está activo, `AttachmentExtractor` extrae `MessagingStyle.Message.getDataUri()` o `Notification.EXTRA_PICTURE`, aplica `AttachmentPolicy` (MIME, límite del tipo, nombre y extensión) y copia el archivo a `cacheDir/bot_attachments/`. `source` siempre es `notification`.
2. Si la notificación es solo un placeholder, la UI permite vincular la **raíz** de WhatsApp con SAF. `WhatsAppStorageDiscovery` recorre el árbol acotado, indexa las carpetas de medios (`WhatsApp Images`, `WhatsApp Documents`, `WhatsApp Audio`, notas de voz…) y guarda el índice y el grant; rechaza una subcarpeta de medios como raíz.
3. Al ejecutar el bot, `WhatsAppMediaResolver` consulta el índice y elige el archivo más cercano al timestamp para el `kind` pedido (`IMAGE`, `DOCUMENT` o `AUDIO`), con la dirección de orden correcta y una ventana de confianza.
4. `BotAndroidAPI` expone los adjuntos de la **notificación en curso** (`getAttachmentPath`, `readAttachmentAsBase64`, `uploadAttachment`): nunca resuelve ids de ejecuciones anteriores.
5. `AttachmentCleanupWorker` corre cada 6 h: borra lo que supera 24 h y expulsa los más antiguos hasta dejar la caché en 200 MB, sin tocar archivos con menos de 1 h.

## 4. Seguridad

- Timeout: 20 s duros por ejecución; el observador de instrucciones corta a los ~19,5 s y también aborta bucles bloqueantes.
- Tamaño máximo del script: 100 KB.
- Rate limit: 100 ejecuciones/min en chats directos y 30/min en grupos (presupuestos separados), 3 min entre descargas de bots distintos.
- HTTP del bot: solo HTTPS a hosts públicos, 3 redirects revalidados, respuesta máxima 1 MB; timeouts de conexión 10 s, lectura 30 s, escritura 15 s.
- Sandbox: `ClassShutter` que veta todas las clases Java y scope sin `Packages`/`java`/`javax`/`getClass`/`importPackage`; patrones peligrosos bloqueados.
- Adjuntos: solo lectura a través de las APIs (notificación + SAF); el bot no abre archivos ni clases Java por su cuenta. Respuestas solo texto.
- Caché de adjuntos: TTL 24 h, tope 200 MB, archivos <1 h protegidos, limpieza cada 6 h.

## 5. Compatibilidad upstream

Cambios mínimos en Watomatic (`NotificationService`, `PreferencesManager`, entrada en Settings). Todo lo demás vive en `com.parishod.watomagic`.

## 6. Dependencias

- **Rhino 1.7.15** (~1.5 MB)
- **OkHttp / Retrofit** — descargas y HTTP del bot
- **WorkManager** — auto-updates

## 7. CI/CD

Builds firmados vía GitHub Actions (`.github/workflows/android-release.yml`). La compuerta **bloqueante** de tests es `.github/workflows/android-main.yml` en `push` a `main`; el tag de release no valida lógica. Ver [GITHUB_ACTIONS_MIGRATION.md](./GITHUB_ACTIONS_MIGRATION.md).
