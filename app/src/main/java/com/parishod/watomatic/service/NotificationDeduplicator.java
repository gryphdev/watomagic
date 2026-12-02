package com.parishod.watomagic.service;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Detecta el repost que WhatsApp genera ~4 s después de una notificación (mismo
 * {@code key} y mismo body, pero distinto {@code postTime}), para no ejecutar dos
 * veces el provider ni responder dos veces. Es un cache en memoria: si el proceso
 * muere se pierde y el duplicado puede volver a pasar; se acepta y se documenta.
 * La ventana se ancla al {@code postTime} original, no al reloj de procesamiento.
 */
public class NotificationDeduplicator {

    /**
     * Ventana para considerar un repost como duplicado. WhatsApp re-publica la
     * notificación ~4 s después; 10 s da margen sin comerse mensajes legítimos
     * idénticos (p. ej. dos "ok" seguidos o dos personas escribiendo lo mismo
     * en un grupo).
     */
    public static final long DUPLICATE_WINDOW_MS = 10_000L;

    /** Tope del cache; el prune por tiempo normalmente lo mantiene mucho más chico. */
    private static final int MAX_ENTRIES = 128;

    private final long windowMs;
    private final Map<String, Entry> seen;

    public NotificationDeduplicator() {
        this(DUPLICATE_WINDOW_MS);
    }

    NotificationDeduplicator(long windowMs) {
        if (windowMs <= 0) {
            throw new IllegalArgumentException("windowMs must be > 0");
        }
        this.windowMs = windowMs;
        this.seen = new LinkedHashMap<String, Entry>() {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, NotificationDeduplicator.Entry> eldest) {
                return size() > MAX_ENTRIES;
            }
        };
    }

    /**
     * @return {@code true} si es el repost de una notificación ya vista dentro de la ventana.
     * Un {@code text} nulo nunca es duplicado: se prefiere procesar de más antes que perder un mensaje.
     */
    public synchronized boolean isDuplicate(String key, String text, long postTimeMillis) {
        if (key == null) {
            return false;
        }
        long postTime = postTimeMillis > 0 ? postTimeMillis : System.currentTimeMillis();

        Entry previous = seen.get(key);
        if (previous != null) {
            long delta = postTime - previous.postTime;
            if (text != null && Objects.equals(previous.text, text) && delta >= 0 && delta <= windowMs) {
                // No se actualiza el timestamp: la ventana queda anclada al primer post.
                return true;
            }
        }

        prune(System.currentTimeMillis());
        seen.put(key, new Entry(text, postTime));
        return false;
    }

    private void prune(long now) {
        Iterator<Map.Entry<String, Entry>> iterator = seen.entrySet().iterator();
        while (iterator.hasNext()) {
            Entry entry = iterator.next().getValue();
            if (now - entry.postTime > windowMs) {
                iterator.remove();
            }
        }
    }

    private static final class Entry {
        final String text;
        final long postTime;

        Entry(String text, long postTime) {
            this.text = text;
            this.postTime = postTime;
        }
    }
}
