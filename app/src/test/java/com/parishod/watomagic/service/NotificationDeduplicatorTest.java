package com.parishod.watomagic.service;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Cubre la detección del repost de WhatsApp: mismo key y mismo body dentro de la
 * ventana se considera duplicado; cualquier otra combinación se procesa normalmente.
 */
public class NotificationDeduplicatorTest {

    @Test
    public void sameKeyAndTextWithinWindow_isDuplicate() {
        NotificationDeduplicator deduplicator = new NotificationDeduplicator();
        long base = System.currentTimeMillis();

        assertFalse(deduplicator.isDuplicate("key-1", "hola", base));
        assertTrue(deduplicator.isDuplicate("key-1", "hola", base + 4_000L));
    }

    @Test
    public void sameKeyDifferentText_isNotDuplicate() {
        NotificationDeduplicator deduplicator = new NotificationDeduplicator();
        long base = System.currentTimeMillis();

        assertFalse(deduplicator.isDuplicate("key-1", "hola", base));
        assertFalse(deduplicator.isDuplicate("key-1", "chau", base + 4_000L));
    }

    @Test
    public void sameKeyAndTextOutsideWindow_isNotDuplicate() {
        NotificationDeduplicator deduplicator = new NotificationDeduplicator(1_000L);
        long base = System.currentTimeMillis();

        assertFalse(deduplicator.isDuplicate("key-1", "hola", base));
        assertFalse(deduplicator.isDuplicate("key-1", "hola", base + 1_500L));
    }

    @Test
    public void differentKeySameTextWithinWindow_isNotDuplicate() {
        NotificationDeduplicator deduplicator = new NotificationDeduplicator();
        long base = System.currentTimeMillis();

        assertFalse(deduplicator.isDuplicate("key-1", "hola", base));
        assertFalse(deduplicator.isDuplicate("key-2", "hola", base + 4_000L));
    }

    @Test
    public void repeatedNullText_isNotDuplicate() {
        NotificationDeduplicator deduplicator = new NotificationDeduplicator();
        long base = System.currentTimeMillis();

        // Sin EXTRA_TEXT no hay evidencia de repost: la segunda también se procesa.
        assertFalse(deduplicator.isDuplicate("key-1", null, base));
        assertFalse(deduplicator.isDuplicate("key-1", null, base + 4_000L));
    }

    @Test
    public void postTimeGoingBackwards_isNotDuplicateAndDoesNotThrow() {
        NotificationDeduplicator deduplicator = new NotificationDeduplicator(1_000L);
        long t0 = 1_000_000L;

        assertFalse(deduplicator.isDuplicate("key-1", "a", t0));
        // El retroceso de reloj no se considera duplicado; la entrada queda
        // re-anclada en t0 - 5000 con el body nuevo.
        assertFalse(deduplicator.isDuplicate("key-1", "b", t0 - 5_000L));
        // Mismo body nuevo, dentro de la ventana respecto del ancla t0 - 5000.
        assertTrue(deduplicator.isDuplicate("key-1", "b", t0 - 5_000L + 500L));
        // Bien pasado el ancla real (t0 - 5000), fuera de la ventana.
        assertFalse(deduplicator.isDuplicate("key-1", "b", t0 + 20_000L));
        // Mismo body pero timestamp anterior al último ancla (t0 + 20000): tampoco duplica.
        assertFalse(deduplicator.isDuplicate("key-1", "b", t0 + 19_000L));
    }

    @Test
    public void exactWindowBoundary_isDuplicate() {
        NotificationDeduplicator deduplicator = new NotificationDeduplicator(1_000L);
        long t0 = 1_000_000L;

        assertFalse(deduplicator.isDuplicate("key-1", "a", t0));
        // El borde de la ventana es inclusivo.
        assertTrue(deduplicator.isDuplicate("key-1", "a", t0 + 1_000L));
    }

    @Test
    public void burstOfReposts_dedupedAgainstFirstPost() {
        NotificationDeduplicator deduplicator = new NotificationDeduplicator(10_000L);
        long t0 = 1_000_000L;

        assertFalse(deduplicator.isDuplicate("key-1", "a", t0));
        // El ancla no se refresca con cada repost: el límite sigue siendo t0.
        assertTrue(deduplicator.isDuplicate("key-1", "a", t0 + 4_000L));
        assertTrue(deduplicator.isDuplicate("key-1", "a", t0 + 8_000L));
        assertFalse(deduplicator.isDuplicate("key-1", "a", t0 + 11_000L));
    }

    @Test
    public void unrelatedKeyBetweenOriginalAndRepost_doesNotLoseEntry() {
        NotificationDeduplicator deduplicator = new NotificationDeduplicator();
        // Base pegada al reloj real: el prune descarta entradas con postTime muy
        // anterior a "ahora", y acá importa que key-1 sobreviva a la entrada de key-2.
        long t0 = System.currentTimeMillis();

        assertFalse(deduplicator.isDuplicate("key-1", "a", t0));
        assertFalse(deduplicator.isDuplicate("key-2", "x", t0 + 1_000L));
        assertTrue(deduplicator.isDuplicate("key-1", "a", t0 + 2_000L));
    }

    @Test
    public void zeroPostTime_isHandled() {
        NotificationDeduplicator deduplicator = new NotificationDeduplicator();

        assertFalse(deduplicator.isDuplicate("key-1", "a", 0L));
        assertTrue(deduplicator.isDuplicate("key-1", "a", 0L));
    }

    @Test
    public void nullKey_isNeverDuplicate() {
        NotificationDeduplicator deduplicator = new NotificationDeduplicator();
        long base = System.currentTimeMillis();

        assertFalse(deduplicator.isDuplicate(null, "hola", base));
        assertFalse(deduplicator.isDuplicate(null, "hola", base + 1_000L));
    }
}
