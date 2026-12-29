package com.parishod.watomagic.replyproviders;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executor;

/**
 * Serializa tareas por clave (p. ej. chat/remitente) sobre un pool compartido.
 * Tareas de una misma clave corren en orden, una por vez; claves distintas pueden
 * avanzar en paralelo. Cuando la cola de una clave queda vacía se elimina del mapa.
 */
final class KeyedSerialExecutor {
    private static final String TAG = "KeyedSerialExecutor";

    private final Executor executor;
    private final Object lock = new Object();
    private final Map<String, Deque<Runnable>> queues = new HashMap<>();

    KeyedSerialExecutor(@NonNull Executor executor) {
        this.executor = executor;
    }

    void execute(@Nullable String key, @NonNull Runnable task) {
        final String safeKey = key != null ? key : "";
        synchronized (lock) {
            Deque<Runnable> queue = queues.get(safeKey);
            if (queue == null) {
                queue = new ArrayDeque<>();
                queue.addLast(task);
                queues.put(safeKey, queue);
                try {
                    executor.execute(() -> drain(safeKey));
                } catch (RuntimeException e) {
                    queues.remove(safeKey);
                    throw e;
                }
            } else {
                queue.addLast(task);
            }
        }
    }

    private void drain(String key) {
        while (true) {
            Runnable next;
            synchronized (lock) {
                Deque<Runnable> queue = queues.get(key);
                if (queue == null) {
                    return;
                }
                if (queue.isEmpty()) {
                    queues.remove(key);
                    return;
                }
                next = queue.peekFirst();
            }

            try {
                next.run();
            } catch (Throwable t) {
                Log.e(TAG, "Task failed for key queue: " + key, t);
            }

            synchronized (lock) {
                Deque<Runnable> queue = queues.get(key);
                if (queue == null) {
                    return;
                }
                queue.pollFirst();
                if (queue.isEmpty()) {
                    queues.remove(key);
                    return;
                }
            }
        }
    }

    int pendingKeyCount() {
        synchronized (lock) {
            return queues.size();
        }
    }
}
