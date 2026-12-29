/**
 * Información de un archivo adjunto (imagen, PDF/TXT o audio)
 */
interface AttachmentInfo {
    id: string;
    mimeType: string;
    size: number;
    hasFile: boolean;
    /** true cuando el adjunto trae un thumbnail listo para preview. */
    hasThumbnail: boolean;
    thumbnailBase64?: string;
    filename?: string | null;
    extension?: string | null;
    /** Solo IMAGE, DOCUMENT o AUDIO. VIDEO y OTHER nunca se emiten. */
    kind?: 'IMAGE' | 'DOCUMENT' | 'AUDIO' | string | null;
    /** Origen del adjunto: siempre la notificación en curso. */
    source?: 'notification' | null;
}

/**
 * Datos de la notificación entrante
 */
interface NotificationData {
    id: number;
    appPackage: string;
    title: string;
    body: string;
    timestamp: number;
    isGroup: boolean;
    isMediaPlaceholder: boolean;
    /** Identificador del usuario/perfil dueño de la notificación. */
    userId: number;
    /** true si la notificación pertenece a un perfil distinto al perfil actual del proceso (típicamente perfil de trabajo). */
    isWorkProfile: boolean;
    attachments: AttachmentInfo[];
}

/**
 * Respuesta esperada del bot
 */
interface BotResponse {
    action: 'KEEP' | 'DISMISS' | 'REPLY' | 'SNOOZE';
    replyText?: string;        // Requerido si action = 'REPLY'
    snoozeMinutes?: number;    // Requerido si action = 'SNOOZE'
    reason?: string;           // Opcional: para logging/debugging
}

/**
 * Resultado de una subida multipart.
 */
interface UploadResult {
    status: number;            // 0 cuando la subida ni siquiera se intentó
    body?: string;             // Cuerpo de la respuesta HTTP
    error?: string;            // Presente cuando status = 0
}

/**
 * APIs de Android disponibles para el bot.
 *
 * Todas son SÍNCRONAS: devuelven el valor directamente, nunca una Promise.
 */
declare const Android: {
    // Logging
    log(level: 'debug' | 'info' | 'warn' | 'error', message: string): void;

    // Storage (persistencia local)
    storageGet(key: string): string | null;
    storageSet(key: string, value: string): void;
    storageRemove(key: string): void;
    storageKeys(): string[];

    // HTTP Requests (síncrono)
    // Timeouts reales del cliente: conexión 10 s, lectura 30 s, escritura 15 s.
    // La URL debe ser https y apuntar a un host público; el cuerpo se limita a 1 MB.
    httpRequest(options: {
        url: string;
        method?: 'GET' | 'POST' | 'PUT' | 'DELETE';
        headers?: Record<string, string>;
        body?: string;
    }): string;

    // Utilidades
    getCurrentTime(): number;
    getAppName(packageName: string): string;
    getenv(key: string): string | null;

    // Attachment access
    getAttachmentPath(id: string): string | null;
    readAttachmentAsBase64(id: string): string | null;
    getAttachmentThumbnail(id: string): string | null;
    /** JSON con {id, filename, extension, kind, mimeType, size, hasFile, source, hasThumbnail}. */
    getAttachmentInfo(id: string): string | null;
    /** JSON array con la misma estructura que getAttachmentInfo. */
    listAttachments(): string;
    /** Devuelve el JSON de {@link UploadResult}. */
    uploadAttachment(url: string, id: string, field?: string,
                     headers?: Record<string, string> | string): string;

    // WhatsApp SAF media folder (requires folder selection in BotConfig)
    hasWhatsAppMediaAccess(): boolean;
    validateWhatsAppMediaAccess(): boolean;
    getWhatsAppStorageInfo(): string;
    readLatestWhatsAppMedia(notificationTimestamp: number, kind?: 'IMAGE' | 'DOCUMENT' | 'AUDIO' | string): string | null;
    readLatestWhatsAppMediaInfo(notificationTimestamp: number, kind?: 'IMAGE' | 'DOCUMENT' | 'AUDIO' | string): string | null;
    /** @deprecated usar readLatestWhatsAppMedia(timestamp, 'IMAGE') */
    readLatestWhatsAppImage(notificationTimestamp: number): string | null;
};

/**
 * API de localStorage estándar (compatible con navegadores)
 * Internamente usa Android.storage* para persistencia
 */
interface Storage {
    readonly length: number;
    getItem(key: string): string | null;
    setItem(key: string, value: string): void;
    removeItem(key: string): void;
    clear(): void;
    key(index: number): string | null;
}

declare const localStorage: Storage;

/**
 * Función principal que debe implementar el bot (síncrona).
 */
declare function processNotification(notification: NotificationData): BotResponse;
