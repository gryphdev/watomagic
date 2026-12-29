# Guía de desarrollo de bots BotJS

**Estado:** ✅ Implementado y funcional
**JavaScript Engine:** Mozilla Rhino 1.7.15 (ES5 + ES6 parcial)

## 1. Panorama general
Los bots son scripts JavaScript auto‑contenidos que implementan `processNotification(notification: NotificationData): BotResponse`. Se ejecutan dentro de Mozilla Rhino, con acceso a un objeto global `Android` que expone APIs de storage, red y utilidades controladas.

**IMPORTANTE:** Rhino soporta ES5 completamente y ES6 parcialmente. No soporta `async/await`. Todas las operaciones son síncronas.

## 2. Requisitos
- Node.js 18+ para linting y bundling local.
- Conocimientos básicos de JavaScript ES5 (sin `async/await`).
- Hosting HTTPS para publicar `bot.js` (GitHub Pages, Cloudflare Pages, S3 + CloudFront, etc.).
- Compromiso con el límite de **100 KB** por script.
- **Restricciones de sintaxis ES5**: No usar `async/await`, preferir `var` sobre `const`/`let`, usar concatenación `+` en lugar de template literals.

## 3. Kit de inicio
1. Copiar `app/src/main/assets/bot-types.d.ts` del repositorio.
2. Crear un nuevo proyecto:
   ```bash
   mkdir watomagic-bot && cd watomagic-bot
   npm init -y
   npm install --save-dev typescript esbuild eslint
   ```
3. Copiar `bot-types.d.ts` en `types/` y referenciarlo desde `tsconfig.json`.

## 4. Estructura recomendada
```
watomagic-bot/
├── src/
│   ├── bot.ts              # Punto de entrada con processNotification
│   └── rules/
│       └── spam.ts
├── dist/
│   └── bot.js              # Salida final (≤100 KB)
├── types/
│   └── bot-types.d.ts
└── package.json
```

## 5. Ejemplo mínimo (ES5 compatible con Rhino)
```javascript
/**
 * Bot de respuesta automática simple
 * Compatible con Rhino (ES5)
 */
function processNotification(notification) {
  Android.log('info', '[BOT] Revisando ' + notification.appPackage);

  if (notification.appPackage === 'com.whatsapp') {
    var lastSent = Android.storageGet('lastReplyTs');
    var now = Android.getCurrentTime();

    if (!lastSent || now - Number(lastSent) > 15 * 60 * 1000) {
      Android.storageSet('lastReplyTs', now.toString());
      return { action: 'REPLY', replyText: 'Estoy reunido, respondo luego.' };
    }
  }

  return { action: 'KEEP' };
}
```

## 6. Patrones útiles
- **Rate limiting**: almacenar marca temporal en `Android.storage*`.
- **Lists dinámicas**: usar `storageKeys()` para enumerar claves por app.
- **HTTP síncrono**: `Android.httpRequest({ url, method, headers, body })` bloquea hasta recibir respuesta. Timeouts reales: conexión 10 s, lectura 30 s, escritura 15 s; la respuesta se limita a 1 MB y solo se permiten `https://` a hosts públicos (máx. 3 redirects revalidados). Siempre devuelve texto; parsearlo con `JSON.parse`.
- **Skip vs. fallo**: `KEEP`, `DISMISS`, `SNOOZE` y `REPLY` sin `replyText` (ausente, `null`, vacío o solo espacios) no responden ni disparan fallback, en chats directos ni en grupos. Un fallo real (excepción lanzada con `throw new Error('motivo')`, timeout, rate limit, acción desconocida o JSON inválido) usa en chats directos el fallback seguro (respuesta estática configurada o `bot_fallback_message` si está vacía o es el mensaje legado "Uhm"/"algo fall"); en grupos queda en silencio.
- **Grupos**: `notification.isGroup` distingue chats grupales; en grupos solo un `REPLY` con texto no vacío responde; el resto de acciones, `REPLY` vacío y fallos quedan en silencio.
- **ES5 syntax**: Usar `var` en lugar de `const`/`let`, concatenación con `+` en lugar de template literals, `function` en lugar de arrow functions.

## 7. Testing local
- Ejecutar con Node.js simulando las APIs:
  ```bash
  node tools/mock-runner.js dist/bot.js fixtures/whatsapp.json
  ```
- **IMPORTANTE**: Asegurar compatibilidad ES5 antes de publicar. Evitar `async/await`, `const`/`let` modernos, template literals, arrow functions.
- Incluir pruebas unitarias simples para reglas críticas.

## 8. Empaquetado
1. Transpilar con esbuild:
   ```bash
   npx esbuild src/bot.ts --bundle --minify --platform=browser --outfile=dist/bot.js
   ```
2. Verificar tamaño:
   ```bash
   wc -c dist/bot.js # debe ser <= 102400
   ```
3. Publicar `dist/bot.js` en un hosting HTTPS y tomar la URL final.

## 9. Checklist de entrega
- [ ] `processNotification` exportado en el scope global.
- [ ] **Compatible con ES5**: Sin `async/await`, sin `const`/`let` modernos, sin template literals, sin arrow functions.
- [ ] Sin uso de `eval`, `Function`, `import()` dinámico ni `XMLHttpRequest`.
- [ ] Manejo de errores con try/catch en llamadas HTTP síncronas.
- [ ] Respeta el timeout de 20 s (el observador de instrucciones corta a ~19,5 s; evitar bucles intensivos).
- [ ] Se documentó propósito y versión al inicio del archivo:
  ```javascript
  /**
   * Bot: Reglas de guardia nocturna
   * Versión: 0.1.0
   * Autor: tu@correo
   * Engine: Rhino (ES5)
   */
  ```

## 10. Lectura de archivos (opcional)

Si el usuario activó acceso a adjuntos, `notification.attachments` contiene metadatos de imágenes, PDF, TXT y audio (`filename`, `extension`, `kind`, `mimeType`, `size`, `hasThumbnail`). `kind` solo puede ser `IMAGE`, `DOCUMENT` o `AUDIO`; `VIDEO` y `OTHER` no se emiten. Límites por defecto: imagen 5 MB, documento 20 MB, audio 16 MB (mínimo configurable 1 MB); Base64 8 MB por defecto y 20 MB máximo. Para imágenes pequeñas se puede usar Base64; para PDF/audio grandes, multipart:

```javascript
if (notification.attachments && notification.attachments.length > 0) {
  var att = notification.attachments[0];
  if (att.kind === 'IMAGE' && att.hasFile) {
    var img = Android.readAttachmentAsBase64(att.id);
  } else if (att.hasFile) {
    var result = JSON.parse(Android.uploadAttachment(
      'https://api.example.com/upload', att.id, 'file'));
  }
}
```

Para placeholders de WhatsApp:

```javascript
if (notification.isMediaPlaceholder && Android.validateWhatsAppMediaAccess()) {
  // readLatestWhatsAppMediaInfo devuelve un STRING JSON, no un objeto.
  var info = JSON.parse(Android.readLatestWhatsAppMediaInfo(notification.timestamp, 'DOCUMENT'));
  var pdfBase64 = Android.readLatestWhatsAppMedia(notification.timestamp, 'DOCUMENT');
}
```

La carpeta SAF que se elige es la **raíz** `WhatsApp` (o `WhatsApp Business`) o una cuenta `accounts/<n>`, nunca una subcarpeta de medios. `readLatestWhatsAppMedia*` solo acepta `IMAGE`, `DOCUMENT` y `AUDIO`; con `VIDEO` u `OTHER` devuelve `null`.

Las respuestas siguen siendo solo texto (`replyText`).

## 11. Recursos
- [Referencia de APIs](./BOT_API_REFERENCE.md)
- [Guía para usuarios](./BOT_USER_GUIDE.md)
- [Arquitectura](./ARCHITECTURE.md)
