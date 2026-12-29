package com.parishod.watomagic.replyproviders;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class KeyedSerialExecutorTest {

    private ExecutorService pool;
    private KeyedSerialExecutor serializer;

    @Before
    public void setUp() {
        pool = Executors.newFixedThreadPool(2, runnable -> {
            Thread thread = new Thread(runnable, "keyed-serial-test");
            thread.setDaemon(true);
            return thread;
        });
        serializer = new KeyedSerialExecutor(pool);
    }

    @After
    public void tearDown() throws InterruptedException {
        pool.shutdownNow();
        assertTrue("El pool de test no terminó", pool.awaitTermination(2, TimeUnit.SECONDS));
    }

    @Test
    public void sameKey_tasksDoNotOverlapAndRunInOrder() throws Exception {
        List<Integer> order = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maxActive = new AtomicInteger();
        CountDownLatch done = new CountDownLatch(2);

        Runnable first = task(1, order, active, maxActive, done);
        Runnable second = task(2, order, active, maxActive, done);

        serializer.execute("chat-a", first);
        serializer.execute("chat-a", second);

        assertTrue(done.await(2, TimeUnit.SECONDS));
        assertEquals(Arrays.asList(1, 2), order);
        assertEquals(1, maxActive.get());
        waitUntilIdle();
    }

    @Test
    public void differentKeys_canProgressConcurrently() throws Exception {
        CountDownLatch bothStarted = new CountDownLatch(2);
        CountDownLatch done = new CountDownLatch(2);

        serializer.execute("chat-a", () -> {
            bothStarted.countDown();
            try {
                bothStarted.await(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            done.countDown();
        });
        serializer.execute("chat-b", () -> {
            bothStarted.countDown();
            try {
                bothStarted.await(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            done.countDown();
        });

        assertTrue("Claves distintas deberían avanzar en paralelo",
                bothStarted.await(2, TimeUnit.SECONDS));
        assertTrue(done.await(2, TimeUnit.SECONDS));
        waitUntilIdle();
    }

    private Runnable task(int id,
                          List<Integer> order,
                          AtomicInteger active,
                          AtomicInteger maxActive,
                          CountDownLatch done) {
        return () -> {
            int current = active.incrementAndGet();
            maxActive.updateAndGet(previous -> Math.max(previous, current));
            order.add(id);
            try {
                Thread.sleep(30);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                active.decrementAndGet();
                done.countDown();
            }
        };
    }

    private void waitUntilIdle() throws InterruptedException {
        long deadline = System.currentTimeMillis() + 2_000L;
        while (serializer.pendingKeyCount() > 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        assertEquals(0, serializer.pendingKeyCount());
    }
}
