/*
 * Stacked Recents for Pixel Launcher - stale-while-revalidate cache.
 * SPDX-License-Identifier: Apache-2.0
 *
 * The hooks run on the launcher's main thread, inside draw/input paths. A synchronous
 * ContentResolver/Provider call there blocks the frame on a Binder round-trip; when the
 * system is busy that wait has exceeded the 5 s input-dispatch timeout and ANR'd the
 * launcher (2026-12-24 log: computeScroll -> readPrefs -> ContentResolver.call).
 *
 * This cache makes reads memory-only: get() returns the last loaded value (or null before
 * the first load) and, when the value is older than the TTL, schedules one background
 * refresh. A failed refresh keeps the old value and backs off before retrying, so a dead
 * provider can neither block the main thread nor stampede it with retries.
 *
 * Pure Java (no Android types) so the policy is unit-testable off-device.
 */
package com.arkui.stackedrecents;

import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Single-value cache: reads never block, refreshes run on a background executor. */
public final class StaleCache<T> {

    /** Loads a fresh value on a background thread. Returning null means "keep the old". */
    public interface Loader<T> {
        T load() throws Exception;
    }

    /** Millisecond clock; injectable so tests can move time without sleeping. */
    interface Clock {
        long nowMs();
    }

    private volatile long ttlMs;
    private final long failureBackoffMs;
    private final Loader<T> loader;
    private final Executor executor;
    private final Clock clock;

    private volatile T value;
    private volatile long loadedAtMs;
    private volatile long nextAttemptAtMs;
    private volatile int generation;
    /**
     * Explicit stale flag for invalidate(). Zeroing loadedAtMs only reads as stale while
     * the TTL is shorter than the clock's age, which stopped being true once the TTL
     * stretched to a day for push-based refresh.
     */
    private volatile boolean invalidated;
    private final AtomicBoolean refreshing = new AtomicBoolean(false);

    public StaleCache(long ttlMs, long failureBackoffMs, Loader<T> loader) {
        this(ttlMs, failureBackoffMs, loader, newDaemonExecutor("stacked-recents-cache"),
                new Clock() {
                    @Override public long nowMs() {
                        return System.currentTimeMillis();
                    }
                });
    }

    StaleCache(long ttlMs, long failureBackoffMs, Loader<T> loader,
            Executor executor, Clock clock) {
        this.ttlMs = ttlMs;
        this.failureBackoffMs = failureBackoffMs;
        this.loader = loader;
        this.executor = executor;
        this.clock = clock;
    }

    /** A single-thread executor on a daemon thread, for background IPC/icon work. */
    static Executor newDaemonExecutor(final String name) {
        return Executors.newSingleThreadExecutor(new ThreadFactory() {
            private final AtomicInteger seq = new AtomicInteger();

            @Override public Thread newThread(Runnable r) {
                Thread t = new Thread(r, name + "-" + seq.incrementAndGet());
                t.setDaemon(true);
                return t;
            }
        });
    }

    /**
     * The last loaded value, or null if none has loaded yet. Never blocks: a stale or
     * missing value schedules a single background refresh and the old value (if any) is
     * returned immediately.
     */
    public T get() {
        T current = value;
        long now = clock.nowMs();
        if (current == null || invalidated || now - loadedAtMs >= ttlMs) {
            maybeRefresh(now);
        }
        return current;
    }

    /**
     * Change how long a loaded value stays fresh. LauncherSettings starts with a short TTL
     * (polling) and stretches it once a push observer is registered, so the settings provider
     * process is no longer woken just to confirm nothing changed.
     */
    public void setTtlMs(long ttlMs) {
        this.ttlMs = ttlMs;
    }

    /** Mark the value stale so the next get() refreshes; the old value stays readable. */
    public void invalidate() {
        generation++;
        invalidated = true;
        nextAttemptAtMs = 0L;
    }

    private void maybeRefresh(long now) {
        if (now < nextAttemptAtMs) return;
        if (!refreshing.compareAndSet(false, true)) return;
        final int gen = generation;
        try {
            executor.execute(new Runnable() {
                @Override public void run() {
                    refresh(gen);
                }
            });
        } catch (Throwable t) {
            refreshing.set(false);
            nextAttemptAtMs = clock.nowMs() + failureBackoffMs;
        }
    }

    private void refresh(int gen) {
        try {
            T next = loader.load();
            if (next != null) {
                value = next;
                // If invalidate() landed while loading, this value may predate the change
                // that invalidated it: keep it readable but stale so the next get reloads.
                if (generation == gen) {
                    loadedAtMs = clock.nowMs();
                    invalidated = false;
                }
                nextAttemptAtMs = 0L;
            } else {
                nextAttemptAtMs = clock.nowMs() + failureBackoffMs;
            }
        } catch (Throwable t) {
            nextAttemptAtMs = clock.nowMs() + failureBackoffMs;
        } finally {
            refreshing.set(false);
        }
    }
}
