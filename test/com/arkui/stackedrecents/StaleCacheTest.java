/*
 * Off-device check of the stale-while-revalidate cache behind LauncherSettings.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.arkui.stackedrecents;

import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public final class StaleCacheTest {

    private static int checks;
    private static int failures;

    private static void ok(String what, boolean cond) {
        checks++;
        if (!cond) {
            failures++;
            System.out.println("FAIL " + what);
        }
    }

    /** Executor that only queues; the test decides when background work runs. */
    private static final class ManualExecutor implements Executor {
        final Queue<Runnable> queue = new ArrayDeque<>();

        @Override public void execute(Runnable r) {
            queue.add(r);
        }

        void drain() {
            Runnable r;
            while ((r = queue.poll()) != null) r.run();
        }
    }

    public static void main(String[] args) {
        final AtomicLong now = new AtomicLong(100_000L);
        StaleCache.Clock clock = now::get;
        ManualExecutor executor = new ManualExecutor();
        AtomicInteger loads = new AtomicInteger();
        final String[] nextValue = {"v1"};
        final boolean[] fail = {false};
        StaleCache<String> cache = new StaleCache<>(500L, 1000L, () -> {
            loads.incrementAndGet();
            if (fail[0]) throw new RuntimeException("provider dead");
            return nextValue[0];
        }, executor, clock);

        // Cold start: get() returns null immediately (caller uses defaults), load queued.
        ok("cold get returns null without blocking", cache.get() == null);
        ok("cold get queued one refresh", executor.queue.size() == 1);
        ok("second cold get does not queue another (single-flight)",
                cache.get() == null && executor.queue.size() == 1);
        executor.drain();
        ok("after refresh value is served", "v1".equals(cache.get()));
        ok("fresh value does not re-queue", executor.queue.isEmpty() && loads.get() == 1);

        // Within TTL no refresh; past TTL stale value is returned and refresh queued.
        now.addAndGet(499L);
        ok("within TTL still fresh", "v1".equals(cache.get()) && executor.queue.isEmpty());
        nextValue[0] = "v2";
        now.addAndGet(1L);
        ok("stale get returns old value immediately", "v1".equals(cache.get()));
        ok("stale get queued refresh", executor.queue.size() == 1);
        ok("repeated stale gets stay single-flight",
                "v1".equals(cache.get()) && executor.queue.size() == 1);
        executor.drain();
        ok("refreshed value served", "v2".equals(cache.get()));

        // Failure keeps the old value and backs off before retrying.
        fail[0] = true;
        now.addAndGet(500L);
        ok("stale before failing refresh", "v2".equals(cache.get()));
        executor.drain();
        int loadsAfterFailure = loads.get();
        ok("failed refresh keeps old value", "v2".equals(cache.get()));
        ok("backoff: no retry queued right after failure", executor.queue.isEmpty());
        now.addAndGet(999L);
        cache.get();
        ok("backoff: still no retry before backoff expires", executor.queue.isEmpty());
        now.addAndGet(1L);
        cache.get();
        ok("retry queued after backoff", executor.queue.size() == 1);
        fail[0] = false;
        nextValue[0] = "v3";
        executor.drain();
        ok("recovery serves new value", "v3".equals(cache.get()));
        ok("loader ran once per attempt", loads.get() == loadsAfterFailure + 1);

        // Null load result also keeps the old value.
        StaleCache<String> nullCache = new StaleCache<>(500L, 1000L,
                () -> null, executor, clock);
        ok("null loader: cold get null", nullCache.get() == null);
        executor.drain();
        ok("null loader: still null, backing off",
                nullCache.get() == null && executor.queue.isEmpty());

        // invalidate() keeps the old value readable and forces a refresh on next get.
        cache.invalidate();
        ok("invalidate keeps old value", "v3".equals(cache.get()));
        ok("invalidate queued refresh", executor.queue.size() == 1);
        nextValue[0] = "v4";
        executor.drain();
        ok("post-invalidate value served", "v4".equals(cache.get()));

        // Executor rejection must not wedge the cache or throw into the caller.
        StaleCache<String> broken = new StaleCache<>(500L, 1000L, () -> "x",
                r -> { throw new RuntimeException("executor dead"); }, clock);
        ok("broken executor: get returns null, no throw", broken.get() == null);
        ok("broken executor: backoff prevents immediate retry", broken.get() == null);

        // Stretching the TTL (push observer registered) stops the periodic refresh that
        // used to wake the settings provider process; invalidate() still forces one.
        StaleCache<String> push = new StaleCache<>(500L, 1000L, () -> "p1", executor, clock);
        ok("push cache cold get null", push.get() == null);
        executor.drain();
        ok("push cache loaded", "p1".equals(push.get()));
        push.setTtlMs(86_400_000L);
        now.addAndGet(3_600_000L);
        ok("long TTL: an hour later still fresh, no refresh queued",
                "p1".equals(push.get()) && executor.queue.isEmpty());
        push.invalidate();
        ok("long TTL: invalidate still queues a refresh",
                "p1".equals(push.get()) && executor.queue.size() == 1);
        executor.drain();

        System.out.println("StaleCacheTest: " + checks + " checks, " + failures + " failures");
        if (failures > 0) System.exit(1);
    }
}
