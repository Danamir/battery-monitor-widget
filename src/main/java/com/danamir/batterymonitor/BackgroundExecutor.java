package com.danamir.batterymonitor;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Lightweight shared background executor for asynchronous disk persistence
 * and off-main-thread widget rendering, with race-safe per-key debouncing.
 */
final class BackgroundExecutor {
    private static final ScheduledThreadPoolExecutor IO_EXECUTOR = createExecutor("BatteryMonitor-IO", Thread.MIN_PRIORITY + 1);
    private static final ScheduledThreadPoolExecutor RENDER_EXECUTOR = createExecutor("BatteryMonitor-Render", Thread.NORM_PRIORITY - 1);

    private static final Map<String, ScheduledFuture<?>> pendingIoTasks = new HashMap<>();
    private static final Map<String, Runnable> pendingIoRunnables = new HashMap<>();
    private static ScheduledFuture<?> pendingAllWidgetsRenderTask;

    private BackgroundExecutor() {
    }

    private static ScheduledThreadPoolExecutor createExecutor(String name, int priority) {
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            t.setPriority(priority);
            return t;
        });
        // Immediately drop cancelled tasks so their captured snapshots can be GC'd
        executor.setRemoveOnCancelPolicy(true);
        return executor;
    }

    /**
     * Schedule a debounced I/O task. If a task with the same key is already pending,
     * it is cancelled and replaced so burst writes coalesce into a single disk flush.
     */
    static synchronized void scheduleIoDebounced(String key, Runnable task, long delayMs) {
        ScheduledFuture<?> existing = pendingIoTasks.get(key);
        if (existing != null) {
            existing.cancel(false);
        }
        final ScheduledFuture<?>[] futureHolder = new ScheduledFuture<?>[1];
        pendingIoRunnables.put(key, task);
        ScheduledFuture<?> future = IO_EXECUTOR.schedule(() -> {
            synchronized (BackgroundExecutor.class) {
                if (pendingIoTasks.get(key) == futureHolder[0]) {
                    pendingIoTasks.remove(key);
                    pendingIoRunnables.remove(key);
                }
            }
            task.run();
        }, delayMs, TimeUnit.MILLISECONDS);
        futureHolder[0] = future;
        pendingIoTasks.put(key, future);
    }

    /**
     * Run an I/O task immediately on the serialized I/O thread, cancelling any
     * debounced task for the same key.
     */
    static synchronized void runIoNow(String key, Runnable task) {
        ScheduledFuture<?> existing = pendingIoTasks.remove(key);
        if (existing != null) {
            existing.cancel(false);
        }
        pendingIoRunnables.remove(key);
        IO_EXECUTOR.execute(task);
    }

    /**
     * Immediately execute all pending debounced I/O tasks on the I/O thread
     * (e.g. when the service is being destroyed or after an isolated broadcast).
     */
    static synchronized void flushPendingIo() {
        flushPendingIo(null);
    }

    /**
     * Immediately execute all pending debounced I/O tasks on the I/O thread,
     * then run {@code onComplete} (if non-null) after they finish.
     */
    static synchronized void flushPendingIo(Runnable onComplete) {
        for (Map.Entry<String, ScheduledFuture<?>> entry : pendingIoTasks.entrySet()) {
            entry.getValue().cancel(false);
            Runnable r = pendingIoRunnables.get(entry.getKey());
            if (r != null) {
                IO_EXECUTOR.execute(r);
            }
        }
        pendingIoTasks.clear();
        pendingIoRunnables.clear();
        if (onComplete != null) {
            IO_EXECUTOR.execute(onComplete);
        }
    }

    /**
     * Schedule a debounced all-widgets render task off the main thread.
     * Only cancels a previously pending all-widgets render (never single-widget renders).
     */
    static synchronized void scheduleRender(Runnable task, long delayMs) {
        if (pendingAllWidgetsRenderTask != null) {
            pendingAllWidgetsRenderTask.cancel(false);
            pendingAllWidgetsRenderTask = null;
        }
        if (delayMs <= 0) {
            RENDER_EXECUTOR.execute(task);
        } else {
            final ScheduledFuture<?>[] futureHolder = new ScheduledFuture<?>[1];
            ScheduledFuture<?> future = RENDER_EXECUTOR.schedule(() -> {
                synchronized (BackgroundExecutor.class) {
                    if (pendingAllWidgetsRenderTask == futureHolder[0]) {
                        pendingAllWidgetsRenderTask = null;
                    }
                }
                task.run();
            }, delayMs, TimeUnit.MILLISECONDS);
            futureHolder[0] = future;
            pendingAllWidgetsRenderTask = future;
        }
    }

    /**
     * Queue a non-cancellable render task (e.g. from goAsync() broadcasts) on the
     * render thread without cancelling any pending debounced all-widgets render.
     */
    static void runRender(Runnable task) {
        RENDER_EXECUTOR.execute(task);
    }
}
