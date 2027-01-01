package com.folios.folioschunkconcorde;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * A thread of its own for the structure start step of one level.
 *
 * <p>Vanilla runs that step on the same queue that schedules all other generation work, so one slow structure (a
 * piece that probes the terrain many times) leaves the other cores waiting to be handed something to do. Here the
 * step still runs one chunk at a time, in the order the queue asked for it, as it did before; only the queue no longer
 * stands still while it does.
 */
public final class StructureLane {
    private static final AtomicInteger THREADS = new AtomicInteger();

    private final ThreadPoolExecutor thread = new ThreadPoolExecutor(1, 1, 10L, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(), task -> {
                Thread created = new Thread(task, "Concorde-Structures-" + THREADS.getAndIncrement());
                created.setDaemon(true);
                created.setPriority(Thread.NORM_PRIORITY - 1);
                return created;
            });
    private final AtomicInteger pending = new AtomicInteger();

    public StructureLane() {
        this.thread.allowCoreThreadTimeOut(true);
    }

    /** Whether earlier steps are still queued or running; later ones must then wait behind them. */
    public boolean busy() {
        return this.pending.get() > 0;
    }

    public <T> CompletableFuture<T> run(Supplier<CompletableFuture<T>> step) {
        CompletableFuture<T> result = new CompletableFuture<>();
        this.pending.incrementAndGet();
        this.thread.execute(() -> {
            CompletableFuture<T> inner;
            try {
                inner = step.get();
            } catch (Throwable error) {
                this.pending.decrementAndGet();
                result.completeExceptionally(error);
                return;
            }
            inner.whenComplete((value, error) -> {
                this.pending.decrementAndGet();
                if (error != null) result.completeExceptionally(error);
                else result.complete(value);
            });
        });
        return result;
    }
}
