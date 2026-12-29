# Guía de uso de Bots JavaScript (BotJS)

**Estado:** ✅ Disponible en la build actual

## Objetivo

Descargar y administrar bots JavaScript que automaticen respuestas a notificaciones de WhatsApp, Telegram, Signal y otras apps, sin modificar el código nativo de Watomagic.

## Antes de empezar

- Android 8.0+ con permisos de notificación y respuesta desde notificaciones.
- Scripts alojados solo en **HTTPS** (máx. **100 KB**).
- Timeout de ejecución: **20 segundos**.
- Motor: Mozilla Rhino (ES5, sin `async/await`).

## Configuración

1. **Ajustes → Bot JavaScript** (`BotConfigActivity`).
2. Activar **Habilitar Bot JavaScript**.
3. Pegar la URL HTTPS de `bot.js` y pulsar **Descargar Bot**.
4. Revisar la tarjeta **Información del Bot** (URL, hash, fecha).
5. **Probar Bot** con una notificación ficticia.

### Opciones avanzadas

| Opción | Función |
|--------|---------|
| Auto-actualización | WorkManager verifica cada 6 h |
| Acceso a archivos en notificaciones | El bot puede leer adjuntos entrantes (imagen, PDF, TXT, audio) |
| Carpeta WhatsApp (SAF) | Lee imágenes, documentos y audio cuando la notif. solo muestra placeholder |
| Variables de entorno | `CLAVE='valor'` por línea, accesibles con `Android.getenv` |
| Modo Debug / Ver Logs | Diagnóstico vía etiqueta `BotJS` |

**Nota:** Las respuestas del bot son solo texto. No se pueden enviar imágenes como reply.

## Adjuntos y carpeta de WhatsApp

El bot puede leer archivos que llegan en la notificación (imagen, PDF, TXT y audio) cuando activás **Acceso a archivos en notificaciones**. Para las notificaciones de WhatsApp que solo muestran un placeholder ("📷 Foto", "🎵 Audio"), podés vincular además la carpeta de WhatsApp para que el bot busque el archivo real.

### Vincular la carpeta

1. En **Ajustes → Bot JavaScript**, tocá **Carpeta WhatsApp (SAF)**.
2. Elegí la **raíz** `WhatsApp` (o `WhatsApp Business`) que muestra el selector de Android. También sirve una raíz de cuenta `accounts/<n>` si tenés varias cuentas.
3. No elijas una subcarpeta de medios como `Media`, `Databases` o `WhatsApp Images`: el selector no puede indexar el resto de la estructura y la vinculación se rechaza.

Watomagic guarda un índice de las carpetas de medios (`WhatsApp Images`, `WhatsApp Documents`, `WhatsApp Audio`, notas de voz, etc.) y conserva el permiso de lectura que otorga Android. No se copian archivos hasta que el bot los necesita.

### Re-vincular

Si cambiás de cuenta, de teléfono o movés la carpeta, usá **Re-vincular** y elegí la raíz de nuevo: la nueva selección reemplaza el vínculo anterior. Las notificaciones nuevas ya usan el índice actualizado.

### Desvincular o permiso revocado

- Para **desvincular**, tocá **Desvincular** en la tarjeta de la carpeta de WhatsApp. También podés quitar el permiso desde los ajustes de Android (*Apps → Watomagic → Permisos → Archivos y multimedia*).
- Si revocás el permiso con la app abierta, Watomagic detecta que el acceso ya no es válido, deja de mostrar la carpeta como vinculada y descarta el índice. El bot recibe `null` en las APIs de WhatsApp SAF hasta que vuelvas a vincular.
- Desvincular no borra los adjuntos ya extraídos de notificaciones anteriores; esos se limpian solos según la caché.

### Límites reales

| Tipo | Por defecto | Máximo configurable |
|---|---|---|
| Imagen | 5 MB | 5 MB |
| Documento (PDF/TXT) | 20 MB | 100 MB |
| Audio | 16 MB | 16 MB |
| Base64 (transporte) | 8 MB | 20 MB |

- El mínimo configurable es **1 MB**.
- Los topes se ajustan en **Límites de adjuntos** dentro de BotConfig. Un archivo que supera su límite no se entrega al bot.
- La caché interna guarda hasta **200 MB** durante **24 h**; los archivos con menos de **1 h** no se borran y la limpieza corre cada **6 h**.
- Los tipos `VIDEO` y `OTHER` no se admiten.

## Comportamiento

Con BotJS activo, `BotJsReplyProvider` procesa cada notificación (serializando por chat para mantener el orden):

- `REPLY` → envía texto personalizado (si `replyText` está ausente, vacío o solo tiene espacios, no responde ni usa fallback)
- `DISMISS` → descarta sin responder ni usar fallback
- `KEEP` → no responde ni usa fallback
- `SNOOZE` → no responde ni usa fallback

Las respuestas conservan saltos de línea; si superan **2000 caracteres** se truncan de forma segura y terminan con `…`; un texto vacío no se envía.

Si el bot falla de verdad (timeout, excepción, rate limit, acción desconocida o JSON inválido), en un **chat directo** Watomagic usa el fallback seguro: la respuesta estática configurada o, si está vacía o es el mensaje legado "Uhm"/"algo fall", el mensaje amigable `bot_fallback_message`. En **grupos** no hay respaldo: los skip (`KEEP`, `DISMISS`, `SNOOZE`, `REPLY` vacío) y las fallas quedan en silencio.

El cooldown entre respuestas usa solo la demora configurada (`autoReplyDelay`), sin un piso artificial de 10 s; los reposts idénticos (misma key y cuerpo en 10 s) se filtran automáticamente.

**Grupos:** con **Direct Messages Only** el grupo se observa (el script corre y se registra, pero nunca se responde); con **All Messages** el grupo responde solo si el bot devuelve `REPLY` con texto no vacío. `KEEP`, `DISMISS`, `SNOOZE`, un `REPLY` vacío, una acción desconocida o un fallo quedan en silencio y no usan fallback.

## Resolución de problemas

| Problema | Causa probable | Acción |
|----------|----------------|--------|
| `Bot validation failed` | >100 KB o patrones prohibidos | Revisar el script |
| `Only HTTPS URLs are allowed` | URL insegura | Usar hosting HTTPS |
| `Bot execution timed out` | API externa lenta o bucle intensivo | Cachear o simplificar |
| Respuestas repetidas | Sin rate limiting en el bot | Usar `Android.storage*` |

## Más información

- [API Reference](./BOT_API_REFERENCE.md)
- [Guía de desarrollo](./BOT_DEVELOPMENT_GUIDE.md)
- [Arquitectura](./ARCHITECTURE.md)
