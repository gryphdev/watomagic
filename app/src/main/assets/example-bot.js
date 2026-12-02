/**
 * Bot de ejemplo para Watomagic
 *
 * Reglas de este ejemplo (importante si lo copias):
 * - JavaScript ES5: sin async/await, sin arrow functions, sin template literals,
 *   sin el operador de coalescencia nula y sin optional chaining. Rhino ejecuta el
 *   bot de forma síncrona.
 * - La API Android.* es síncrona: devuelve el valor, nunca una Promise.
 * - Los métodos que devuelven JSON entregan un STRING: hay que hacer JSON.parse().
 */

function processNotification(notification) {
    Android.log('info', 'Procesando notificación de: ' + notification.title);

    // Ejemplo 1: Descartar notificaciones de apps específicas
    if (notification.appPackage === 'com.annoying.app') {
        return {
            action: 'DISMISS',
            reason: 'App bloqueada por el usuario'
        };
    }

    // Ejemplo 2: Auto-respuesta con rate limiting de 1 hora
    // Puedes usar localStorage (API estándar) o Android.storage* (ambos funcionan igual)
    if (notification.appPackage === 'com.whatsapp') {
        // Opción A: Usando localStorage (sintaxis estándar del navegador)
        var lastReply = localStorage.getItem('lastAutoReply');
        var now = Android.getCurrentTime();

        if (!lastReply || now - parseInt(lastReply, 10) > 3600000) {
            localStorage.setItem('lastAutoReply', now.toString());

            return {
                action: 'REPLY',
                replyText: 'Estoy ocupado ahora. Te respondo pronto!'
            };
        }

        // Opción B: También puedes usar Android.storage* directamente
        // var lastReply = Android.storageGet('lastAutoReply');
        // Android.storageSet('lastAutoReply', now.toString());
    }

    // Ejemplo 3: Usar API externa para clasificación inteligente
    // Android.httpRequest(options) es SÍNCRONO y devuelve el cuerpo como string.
    if (notification.title && notification.title.toLowerCase().indexOf('urgente') !== -1) {
        try {
            var response = Android.httpRequest({
                url: 'https://api.example.com/classify',
                method: 'POST',
                headers: {
                    'Content-Type': 'application/json',
                    'Authorization': 'Bearer YOUR_API_KEY'
                },
                body: JSON.stringify({
                    title: notification.title,
                    body: notification.body,
                    app: notification.appPackage
                })
            });

            var result = JSON.parse(response);

            if (result.priority < 5) {
                return {
                    action: 'DISMISS',
                    reason: 'Prioridad baja según IA'
                };
            }
        } catch (error) {
            Android.log('error', 'Error en API: ' + error.message);
        }
    }

    // Ejemplo 4: Reglas basadas en horario
    var hour = new Date().getHours();
    if ((hour >= 23 || hour < 7) && (!notification.title || notification.title.indexOf('alarma') === -1)) {
        return {
            action: 'SNOOZE',
            snoozeMinutes: 480,
            reason: 'Horario de sueño'
        };
    }

    // Ejemplo 5: Detectar spam con patrones
    var spamPatterns = [
        /ganaste/i,
        /haz clic aquí/i,
        /regalo gratis/i,
        /oferta limitada/i
    ];

    var titleText = notification.title ? notification.title : '';
    var bodyText = notification.body ? notification.body : '';
    var fullText = titleText + ' ' + bodyText;
    for (var i = 0; i < spamPatterns.length; i++) {
        if (spamPatterns[i].test(fullText)) {
            return {
                action: 'DISMISS',
                reason: 'Spam detectado'
            };
        }
    }

    // Ejemplo 6: Rastrear frecuencia de notificaciones por app
    var appNotifKey = 'notif_count_' + notification.appPackage;
    var count = parseInt(localStorage.getItem(appNotifKey) || '0', 10) + 1;
    localStorage.setItem(appNotifKey, count.toString());

    if (count > 10) {
        var appName = Android.getAppName(notification.appPackage);
        Android.log('warn', appName + ' envió ' + count + ' notificaciones');

        return {
            action: 'DISMISS',
            reason: 'Demasiadas notificaciones de esta app'
        };
    }

    // Ejemplo 7: Procesar adjuntos (imagen, PDF/TXT o audio)
    if (notification.attachments && notification.attachments.length > 0) {
        Android.log('info', 'Notificación contiene ' + notification.attachments.length + ' archivo(s)');

        var firstAttachment = notification.attachments[0];
        var kind = resolveKind(firstAttachment);

        // Obtener thumbnail si está disponible (solo imágenes)
        if (firstAttachment.thumbnailBase64) {
            Android.log('info', 'Thumbnail disponible para preview');
        }

        // Imagen: se puede enviar como Base64 si respeta el límite configurado
        if (kind === 'IMAGE' && firstAttachment.hasFile) {
            try {
                var imageBase64 = Android.readAttachmentAsBase64(firstAttachment.id);
                if (imageBase64) {
                    Android.log('info', 'Imagen leída: ' + imageBase64.length + ' caracteres base64');

                    // Aquí podrías enviar la imagen a una API externa para análisis
                    // var analysis = Android.httpRequest({
                    //     url: 'https://api.example.com/analyze-image',
                    //     method: 'POST',
                    //     headers: { 'Content-Type': 'application/json' },
                    //     body: JSON.stringify({ image: imageBase64 })
                    // });

                    return {
                        action: 'REPLY',
                        replyText: 'Gracias por la imagen! La he recibido correctamente.'
                    };
                }
            } catch (error) {
                Android.log('error', 'Error leyendo imagen: ' + error.message);
            }
        }

        // PDF/TXT: mejor subirlo como multipart (streaming, sin Base64)
        if (kind === 'DOCUMENT' && firstAttachment.hasFile) {
            try {
                var documentResponse = Android.uploadAttachment(
                    'https://api.example.com/upload',
                    firstAttachment.id,
                    'document',
                    { 'Authorization': 'Bearer YOUR_API_KEY' }
                );
                var documentUpload = JSON.parse(documentResponse);
                Android.log('info', 'Documento subido: HTTP ' + documentUpload.status);
                if (documentUpload.status >= 200 && documentUpload.status < 300) {
                    return {
                        action: 'REPLY',
                        replyText: 'Recibí tu documento, lo estoy revisando.'
                    };
                }
                Android.log('warn', 'Subida rechazada: ' + documentUpload.error);
            } catch (error) {
                Android.log('error', 'Error subiendo documento: ' + error.message);
            }
        }

        // Audio: también conviene multipart por el tamaño
        if (kind === 'AUDIO' && firstAttachment.hasFile) {
            try {
                var audioResponse = Android.uploadAttachment(
                    'https://api.example.com/upload',
                    firstAttachment.id
                );
                var audioUpload = JSON.parse(audioResponse);
                Android.log('info', 'Audio subido: HTTP ' + audioUpload.status);
                if (audioUpload.status >= 200 && audioUpload.status < 300) {
                    return {
                        action: 'REPLY',
                        replyText: 'Recibí tu audio, lo escucho en un momento.'
                    };
                }
                Android.log('warn', 'Subida rechazada: ' + audioUpload.error);
            } catch (error) {
                Android.log('error', 'Error subiendo audio: ' + error.message);
            }
        }
    }

    // Ejemplo 8: Media de WhatsApp vía SAF (caso común — solo placeholder 📷 en notificación)
    if (notification.isMediaPlaceholder && Android.validateWhatsAppMediaAccess()) {
        try {
            // readLatestWhatsAppMediaInfo devuelve un STRING JSON, no un objeto.
            var mediaInfoJson = Android.readLatestWhatsAppMediaInfo(notification.timestamp, 'IMAGE');
            if (mediaInfoJson) {
                var mediaInfo = JSON.parse(mediaInfoJson);
                Android.log('info', 'Media WA detectada: ' + mediaInfo.displayName);
            }
            var imageBase64 = Android.readLatestWhatsAppMedia(notification.timestamp, 'IMAGE');
            if (imageBase64) {
                Android.log('info', 'Imagen WA leída vía SAF: ' + imageBase64.length + ' chars base64');
                // Android.httpRequest({ url: 'https://api.example.com/ocr', method: 'POST', ... });
                return {
                    action: 'REPLY',
                    replyText: 'Recibí tu imagen, la estoy procesando.'
                };
            }
        } catch (error) {
            Android.log('error', 'Error leyendo media WA: ' + error.message);
        }
    }

    // Por defecto: mantener notificación
    return {
        action: 'KEEP'
    };
}

/**
 * Deduce el tipo del adjunto sin depender de que la notificación traiga `kind`.
 * Devuelve 'IMAGE', 'DOCUMENT', 'AUDIO' o '' si no se puede clasificar.
 */
function resolveKind(attachment) {
    if (attachment.kind) {
        return String(attachment.kind).toUpperCase();
    }
    var mime = attachment.mimeType ? String(attachment.mimeType).toLowerCase() : '';
    var slash = mime.indexOf('/');
    var prefix = slash > 0 ? mime.substring(0, slash) : '';
    if (prefix === 'image') {
        return 'IMAGE';
    }
    if (prefix === 'application' || prefix === 'text') {
        return 'DOCUMENT';
    }
    if (prefix === 'audio') {
        return 'AUDIO';
    }
    return '';
}
