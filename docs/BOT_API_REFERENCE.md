# BotJS API Reference

**Versión del documento:** 0.9 (2026-12-29)
**JavaScript Engine:** Mozilla Rhino 1.7.15 (ES5 + ES6 parcial, sin `async/await`)
**Estado:** ✅ Implementado y funcional
**Cambios en v0.9:** metadatos de perfil en `NotificationData` (`userId`, `isWorkProfile`)
**Cambios en v0.8:** timeout de 20 s, serialización por chat (pool de 4 hilos), skip sin fallback para `KEEP`/`DISMISS`/`SNOOZE`/`REPLY` sin texto, cuerpo con saltos de línea y truncado seguro a 2000 caracteres
**Cambios en v0.7:** límites reales por tipo, contrato HTTP síncrono, sandbox y timeout del motor, `kind` sin `VIDEO`/`OTHER`, `source` solo `notification`
**Cambios en v0.6:** adjuntos multi-tipo (imagen, PDF, TXT, audio), metadata ampliada, multipart nativo y media SAF por tipo
**Cambios en v0.5:** APIs de adjuntos y WhatsApp SAF; respuestas solo texto (sin envío de imágenes)
**Cambios en v0.4:** Exposición de métodos Android con `FunctionObject` y `ScriptableObject`
**Cambios en v0.3:** Objeto global `localStorage`

---

## 1. Tipos principales

### NotificationData
| Campo | Tipo | Descripción |
|-------|------|-------------|
| `id` | `number` | Identificador incremental de la notificación. |
| `appPackage` | `string` | Nombre de paquete Android (`com.whatsapp`, etc.). |
| `title` | `string` | Título mostrado en la notificación. |
| `body` | `string` | Texto completo del mensaje, extraído en orden `EXTRA_BIG_TEXT` → último mensaje de MessagingStyle/`EXTRA_MESSAGES` → `EXTRA_TEXT`, preservando saltos de línea. |
| `timestamp` | `number` | Epoch en milisegundos. |
| `isGroup` | `boolean` | `true` si la notificación pertenece a un chat grupal. |
| `isMediaPlaceholder` | `boolean` | `true` si el cuerpo es placeholder de media (ej. "📷 Foto"). |
| `userId` | `number` | Identificador del usuario/perfil dueño de la notificación (en Android suele ser `0` para el perfil personal). |
| `isWorkProfile` | `boolean` | `true` si la notificación pertenece a un perfil distinto al perfil actual del proceso (típicamente perfil de trabajo cuando el bot corre en el perfil personal). |
| `attachments` | `AttachmentInfo[]` | Archivos extraídos (imagen, PDF, TXT, audio; requiere **Acceso a adjuntos** en BotConfig). |

### AttachmentInfo
| Campo | Tipo | Descripción |
|-------|------|-------------|
| `id` | `string` | Identificador único del adjunto en la sesión del bot. |
| `mimeType` | `string` | Tipo MIME detectado (ej. `image/jpeg`, `application/pdf`). |
| `size` | `number` | Tamaño en bytes. El tope depende del tipo (ver §4.1). |
| `hasFile` | `boolean` | `true` si el archivo está disponible en sandbox. |
| `thumbnailBase64` | `string?` | Miniatura JPEG en Base64 para preview. Solo imágenes. |
| `hasThumbnail` | `boolean` | `true` si `thumbnailBase64` está disponible (imágenes). |
| `filename` | `string?` | Nombre visible saneado, con extensión. |
| `extension` | `string?` | Extensión canónica sin punto (`jpg`, `pdf`, `txt`, `opus`). |
| `kind` | `string?` | Tipo lógico: solo `IMAGE`, `DOCUMENT` o `AUDIO`. `VIDEO` y `OTHER` no se emiten. |
| `source` | `string?` | Origen: siempre `notification`. |

### BotResponse
| Campo | Tipo | Obligatorio | Descripción |
|-------|------|-------------|-------------|
| `action` | `'KEEP' \| 'DISMISS' \| 'REPLY' \| 'SNOOZE'` | Sí | Acción solicitada. |
| `replyText` | `string` | Solo para `REPLY` | Texto que se enviará como respuesta. |
| `snoozeMinutes` | `number` | Solo para `SNOOZE` | Minutos que la notificación debe posponerse. |
| `reason` | `string` | No | Texto para logs y diagnósticos. |

En chats **directos** `REPLY` con `replyText` no vacío envía texto; `KEEP`, `DISMISS`, `SNOOZE` y `REPLY` sin texto (ausente, `null`, vacío o solo espacios) no responden y **no** disparan fallback. Las fallas reales (timeout, excepción, rate limit, acción desconocida, JSON inválido) usan el fallback seguro en chats directos. En **grupos** solo `REPLY` con texto no vacío produce envío; los skip y las fallas quedan en silencio. El texto de `REPLY` preserva saltos de línea; si supera **2000 caracteres** se trunca de forma segura (sin partir pares surrogate) y termina con `…`; un texto vacío no se envía.

### Resultados y errores
- Si `processNotification` lanza una excepción o retorna un valor inválido, Watomagic registra `BotExecutionException` y usa el fallback seguro en chats directos; en grupos el fallo queda en silencio. El fallback seguro usa la respuesta estática configurada o, si está vacía o es el mensaje legado "Uhm"/"algo fall", el recurso `bot_fallback_message`.
- Toda respuesta debe ser serializable a JSON. Valores `undefined` se descartan automáticamente.

---

## 2. Objeto global `Android`

### `Android.log(level, message)`
- `level`: `'debug' | 'info' | 'warn' | 'error'`
- Escribe en Logcat con la etiqueta `BotJS`.

### `Android.storageGet(key)`
- Retorna `string | null`.
- Espacio aislado `bot_storage` (SharedPreferences). No hay un número máximo de claves impuesto por Watomagic.

### `Android.storageSet(key, value)`
- Guarda `value` (string) usando `apply()`. Se sobrescribe si existe.

### `Android.storageRemove(key)`
- Elimina la clave indicada.

### `Android.storageKeys()`
- Devuelve `string[]` con todas las claves almacenadas.

---

## 3. Objeto global `localStorage`

**Disponible desde:** v0.2 (2025-01-21)

Watomagic proporciona un objeto `localStorage` global compatible con la API estándar del navegador. Internamente usa `Android.storage*` para persistencia.

### `localStorage.getItem(key)`
- Retorna `string | null`.
- Equivalente a `Android.storageGet(key)`.

### `localStorage.setItem(key, value)`
- Guarda `value` (string) de forma persistente.
- Equivalente a `Android.storageSet(key, value)`.

### `localStorage.removeItem(key)`
- Elimina la clave indicada.
- Equivalente a `Android.storageRemove(key)`.

### `localStorage.clear()`
- Elimina todas las claves almacenadas.

### `localStorage.key(index)`
- Retorna `string | null` con la clave en el índice dado (0-based).

### `localStorage.length`
- Propiedad de solo lectura que retorna el número de claves almacenadas.
- Se calcula dinámicamente en cada acceso.

**Ejemplo de uso:**
```javascript
// Sintaxis estándar de localStorage
localStorage.setItem('lastReply', Date.now().toString());
var lastReply = localStorage.getItem('lastReply');

// También puedes usar Android.storage* directamente
Android.storageSet('lastReply', Date.now().toString());
var lastReply = Android.storageGet('lastReply');
```

---

## 4. Objeto global `Android` (continuación)

### `Android.httpRequest(options)`
```ts
type HttpMethod = 'GET' | 'POST' | 'PUT' | 'DELETE';

interface HttpRequestOptions {
  url: string;                   // HTTPS obligatorio, host público
  method?: HttpMethod;           // Default: 'GET'
  headers?: Record<string,string>;
  body?: string;                 // Se envía tal cual, no se serializa automáticamente
}
```
- Retorna `string` con el cuerpo de la respuesta. Es **síncrona**: bloquea hasta recibir la respuesta o agotar los timeouts; no devuelve una Promise.
- Timeouts del cliente: conexión **10 s**, lectura **30 s**, escritura **15 s**.
- La respuesta está limitada a **1 MB**; un cuerpo mayor lanza un error.
- Solo `https://` y hosts públicos (se rechazan loopback, redes privadas y link-local).
- Sigue como máximo **3 redirects**; cada `Location` se revalida como `https://` a host público. Un 301/302/303 tras `POST`/`PUT` degrada a `GET`; 307/308 conservan método y cuerpo.
- Si la respuesta no es 2xx o la red falla, lanza una excepción con el mensaje del error. No hay códigos de error HTTP propios.

### `Android.getCurrentTime()`
- Retorna `number` (epoch ms). Ideal para rate limiting.

### `Android.getAppName(packageName)`
- Retorna el nombre legible (por ejemplo, "WhatsApp").

### `Android.getAttachmentPath(id)`
- Retorna la ruta absoluta del adjunto en sandbox, o `null`.
- Solo acepta ids de la **notificación en curso**; un id de una ejecución anterior devuelve `null`.

### `Android.getAttachmentInfo(id)`
- Retorna un **string JSON** con `{id, filename, extension, kind, mimeType, size, hasFile, source, hasThumbnail}`, o `null` si el id no pertenece a la ejecución actual. Hay que parsearlo con `JSON.parse(...)`.

### `Android.listAttachments()`
- Retorna un **string JSON** con un array de la misma estructura de `getAttachmentInfo` para todos los adjuntos de la notificación.

### `Android.readAttachmentAsBase64(id)`
- Lee el adjunto completo como Base64, o `null`.
- Solo acepta ids de la **notificación en curso**.
- Aplica el tope configurable de Base64 (por defecto **8 MB** binarios, máximo **20 MB**). Si el archivo lo supera, retorna `null`; para archivos grandes usar `uploadAttachment`.

### `Android.getAttachmentThumbnail(id)`
- Retorna el thumbnail Base64 del adjunto, o `null` si no tiene (documentos y audio no generan thumbnail). No lanza excepción.

### `Android.uploadAttachment(url, id, field?, headers?)`
- Sube el adjunto con `multipart/form-data` usando streaming: no carga el archivo entero en memoria.
- `url`: obligatoriamente `https://`.
- `field`: nombre del campo del formulario (por defecto `"file"`).
- `headers`: string JSON opcional con headers extra, por ejemplo `'{"Authorization":"Bearer ..."}'`. No permite sobrescribir `Content-Type` ni `Content-Length`.
- Envía `Content-Disposition` con el `filename` saneado (incluye `filename*` RFC 5987), `Content-Type` del adjunto y `Content-Length` fijado al tamaño realmente leído. Timeouts: conexión **10 s**, lectura **30 s**, escritura **15 s**.
- Sigue como máximo **3 redirects** revalidando cada `Location`: nunca convierte el `POST` en `GET` ni degrada a `http://`. La respuesta está limitada a **1 MB**.
- Retorna un JSON `{status, body}`. En errores de red o validación retorna `{status: 0, error: "..."}` sin stacktrace.
- Solo acepta ids de la **notificación en curso**.
- Rechaza archivos inexistentes o que superen el límite del tipo.

### `Android.hasWhatsAppMediaAccess()`
- `true` si el usuario vinculó la raíz de WhatsApp vía SAF en BotConfig (raíz `WhatsApp`, `WhatsApp Business` o una cuenta `accounts/<n>`).
- Alias compatible de `validateWhatsAppMediaAccess()`.

### `Android.validateWhatsAppMediaAccess()`
- `true` si el permiso SAF sigue vigente y la carpeta puede leerse.

### `Android.getWhatsAppStorageInfo()`
- Retorna un **string JSON** con el índice cacheado de carpetas de WhatsApp: `{valid, profile, folders:[{kind, name}], reason}`. Hay que parsearlo con `JSON.parse(...)`.
- No expone `documentId` ni rutas internas. `reason` es un código estable (`not_indexed`, `empty_tree`, etc.).

### `Android.readLatestWhatsAppMedia(timestamp, kind?)`
- Resuelve el archivo más cercano al timestamp en la carpeta SAF y lo retorna como Base64 crudo (sin recomprimir).
- `kind`: solo `IMAGE`, `DOCUMENT` o `AUDIO`. Si se omite o es vacío, usa `IMAGE` por compatibilidad.
- `VIDEO` y `OTHER` no se aceptan: la llamada devuelve `null` (no lanza).
- Aplica el tope del tipo correspondiente. Retorna `null` si no hay acceso, no hay candidato o se supera el límite.

### `Android.readLatestWhatsAppMediaInfo(timestamp, kind?)`
- Retorna un **string JSON** `{displayName, mime, size, lastModified, confidence}` del archivo resuelto, o `null`. Hay que parsearlo con `JSON.parse(...)`.
- Mismo criterio de `kind` que `readLatestWhatsAppMedia` (solo `IMAGE`, `DOCUMENT`, `AUDIO`; `VIDEO`/`OTHER` → `null`).

### `Android.readLatestWhatsAppImage(notificationTimestamp)`
- **Deprecado.** Alias de `readLatestWhatsAppMedia(timestamp, 'IMAGE')`.
- Retorna la imagen en Base64 tomada de la carpeta SAF, o `null`.


### `Android.getenv(key)`
- Retorna variable de entorno configurada en BotConfig, o `null`.

---

## 4.1 Adjuntos (imagen, PDF, TXT y audio)

### Fuentes soportadas (recepción)
Los adjuntos de la notificación se extraen **desde la notificación**, no desde carpetas de WhatsApp (`/Android/media/com.whatsapp/`). Fuentes, en orden de prioridad:

1. `MessagingStyle.Message.getDataUri()` — apps de mensajería modernas.
2. `Notification.EXTRA_PICTURE` — bitmap embebido en `extras` (el código no lee `EXTRA_BIG_PICTURE`).

Por eso `AttachmentInfo.source` siempre vale `notification`. La carpeta de WhatsApp vía SAF es un camino **aparte** para placeholders (§“WhatsApp vía SAF”), no una fuente de `attachments`.

Los archivos se copian a `cacheDir/bot_attachments/` (almacenamiento interno de la app). Requiere activar **Acceso a adjuntos** en BotConfig. Las imágenes se recomprimen y generan thumbnail; PDF, TXT y audio se copian byte a byte sin thumbnail.

**Caché:** TTL de **24 h**, tope total de **200 MB** y limpieza cada **6 h**. Los archivos con menos de **1 h** de antigüedad nunca se borran, ni siquiera si la caché supera el tope.

### Tipos y límites

| Tipo (`kind`) | MIME admitidos | Por defecto | Máximo configurable | Transporte recomendado |
|---|---|---|---|---|
| `IMAGE` | `image/jpeg`, `image/png`, `image/webp`, `image/gif` | **5 MB** | **5 MB** | Base64 si es pequeño; multipart si no |
| `DOCUMENT` | `application/pdf`, `text/plain` | **20 MB** | **100 MB** | Multipart |
| `AUDIO` | `audio/aac`, `amr`, `mpeg`, `mp4`, `ogg`, `opus`, `x-m4a` | **16 MB** | **16 MB** | Multipart |

- Solo se aceptan esos tres tipos. `VIDEO` y `OTHER` se rechazan siempre: no hay opt-in ni extracción.
- Cada límite se configura en BotConfig entre **1 MB** (mínimo) y el **máximo configurable** de la tabla.
- El tope de Base64 es independiente: **8 MB** por defecto y **20 MB** máximo configurable.
- Un archivo que supera el límite de su tipo no se extrae (`hasFile = false`); `uploadAttachment` también lo rechaza.

### Base64 vs. multipart
- **Base64** (`readAttachmentAsBase64`): simple, pero infla el payload ~33 % y se carga entero en memoria. Usarlo solo para archivos pequeños.
- **Multipart** (`uploadAttachment`): streaming desde disco, sin OOM, con `Content-Length` conocido. Es la vía para PDF y audio grandes. También se puede usar `getAttachmentPath(id)` si el bot necesita el archivo local.
- El `RequestBody` declara un `Content-Length` fijo (`contentLength()`) y evita buffers intermedios; el archivo se lee en bloques de 8 KB.
- **Chunk/streaming:** el cuerpo multipart se escribe por bloques directamente al socket; no se parte en varios requests ni se guarda una copia temporal.

### WhatsApp vía SAF
Cuando la notificación solo muestra un placeholder (ej. "📷 Foto"), el archivo real puede estar en la carpeta de WhatsApp elegida por el usuario.

**Qué carpeta elegir:** la **raíz** `WhatsApp` (o `WhatsApp Business`) dentro del árbol SAF, que contiene las carpetas `Media`, `Databases`, etc. También se acepta una raíz de cuenta `accounts/<n>`. **No** elijas una subcarpeta de medios (`Media`, `Databases`, `WhatsApp Images`…): el descubrimiento la rechaza porque no puede indexar el resto de la estructura.

Tras vincular la raíz en BotConfig:

```javascript
if (notification.isMediaPlaceholder && Android.validateWhatsAppMediaAccess()) {
    var documentBase64 = Android.readLatestWhatsAppMedia(notification.timestamp, 'DOCUMENT');
    var info = JSON.parse(Android.readLatestWhatsAppMediaInfo(notification.timestamp, 'DOCUMENT'));
    var storage = JSON.parse(Android.getWhatsAppStorageInfo());
}
```

`readLatestWhatsAppMedia` devuelve los bytes crudos del archivo en Base64 (no recomprime imágenes), aplica el tope del tipo y retorna `null` si no hay candidato. `readLatestWhatsAppMediaInfo` devuelve un **string JSON**: hay que hacer `JSON.parse(...)`. `confidence` en la metadata indica qué tan cerca estaba del timestamp.

**Las respuestas del bot son solo texto.** No es posible enviar archivos como reply vía notificaciones (WhatsApp no lo soporta).

---

## 5. Restricciones del sandbox
- Tiempo máximo de ejecución: **20 s** (20000 ms). El observador de instrucciones corta antes, a los **~19,5 s** (~19500 ms), y también aborta bucles `while(true)` y llamadas bloqueantes.
- **Sin acceso a clases Java**: un `ClassShutter` veta todas las clases y el scope no expone `Packages`, `java`, `javax`, `getClass`, `getClassLoader`, `importPackage` ni `JavaAdapter`.
- No hay acceso a `require`, `import`, `XMLHttpRequest`, `fetch`, `navigator`.
- El motor usa nivel de lenguaje **ES6**, pero **no** soporta `async/await`: todas las APIs son síncronas.
- **`localStorage` está disponible** (implementación personalizada que usa `Android.storage*`).
- `Math.random()` está permitido pero usa la implementación de Rhino (no criptográfica).
- Las ejecuciones se serializan por chat (clave `paquete|título`, con fallback a la key/id) sobre un pool acotado de **4 hilos** (`KeyedSerialExecutor`), preservando el orden de notificaciones del mismo chat; el contexto Rhino se destruye al terminar cada ejecución.
- Tamaño máximo del script: **100 KB**.

La app sí puede leer adjuntos y la carpeta SAF por su cuenta; el bot solo los ve a través de las APIs de este documento, nunca abriendo archivos o clases Java.

---

## 6. Errores en ejecución
El contrato no usa códigos de error propios (ni `BOT_*`). Lo que el bot observa es:

| Situación | Qué ocurre |
|-----------|------------|
| Script > 100 KB o con patrones prohibidos (`eval`, `Function`, `__proto__`, `import()`) | La ejecución no arranca: `Bot validation failed`. |
| El bot supera el tiempo de instrucciones o el timeout duro | `Bot execution timed out`. En chat directo se usa el fallback seguro; en grupos no se envía nada. |
| Se supera el rate limit (100/min en directos, 30/min en grupos, presupuestos separados) | `Rate limit exceeded`; el bot no se ejecuta. En chat directo se usa el fallback seguro; en grupos no se envía nada. |
| `httpRequest` recibe URL no HTTPS/host no público, respuesta no 2xx o cuerpo > 1 MB | Lanza una excepción con el mensaje del error. |
| `uploadAttachment` no puede validar la URL, el archivo o la red | Retorna `{status: 0, error: "..."}` en vez de lanzar. |

---

## 7. Versionado y compatibilidad
- **Versión 0.9** (actual): metadatos de perfil en `NotificationData` (`userId`, `isWorkProfile`).
- **Versión 0.8**: timeout de 20 s, serialización por chat con pool de 4 hilos, skip sin fallback para `KEEP`/`DISMISS`/`SNOOZE`/`REPLY` sin texto, cuerpo con saltos de línea y truncado seguro a 2000 caracteres.
- **Versión 0.7**: contrato HTTP síncrono y límites reales documentados; sandbox y timeout del motor; `kind` solo `IMAGE`/`DOCUMENT`/`AUDIO`.
- **Versión 0.6**: adjuntos multi-tipo, metadata ampliada, multipart y media SAF por tipo.
- **Versión 0.5**: lectura de adjuntos, SAF WhatsApp, `getenv`.
- **Versión 0.4**: exposición de métodos Android con `FunctionObject`.
- **Versión 0.3**: `localStorage` global.
- Los bots deberían declarar la versión esperada:
  ```javascript
  // BotJS API: 0.9
  ```

---

## 8. Recursos relacionados
- [Guía de desarrollo](./BOT_DEVELOPMENT_GUIDE.md)
- [Guía de usuario](./BOT_USER_GUIDE.md)
- [Arquitectura](./ARCHITECTURE.md)
