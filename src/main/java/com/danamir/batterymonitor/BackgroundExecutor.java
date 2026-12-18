package com.danamir.batterymonitor;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Lightweight shared background executor for asynchronous disk persistence
 * and off-main-thread widget rendering, with built-in per-key debouncing.
 */
final class BackgroundExecutor {
    private static final ScheduledExecutorService IO_EXECUTOR =
        Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "BatteryMonitor-IO");
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY + 1);
            return t;
        });

    private static final ScheduledExecutorService RENDER_EXECUTOR =
        Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "BatteryMonitor-Render");
            t.setDaemon(true);
            t.setPriority(Thread.NORM_PRIORITY - 1);
            return t;
        });

    private static final Map<String, ScheduledFuture<?>> pendingIoTasks = new HashMap<>();
    private static final Map<String, Runnable> pendingIoRunnables = new HashMap<>();
    private static ScheduledFuture<?> pendingRenderTask;

    private BackgroundExecutor() {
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
        pendingIoRunnables.put(key, task);
        ScheduledFuture<?> future = IO_EXECUTOR.schedule(() -> {
            synchronized (BackgroundExecutor.class) {
                pendingIoTasks.remove(key);
                pendingIoRunnables.remove(key);
            }
            task.run();
        }, delayMs, TimeUnit.MILLISECONDS);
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
     * (e.g. when the service is being destroyed).
     */
    static synchronized void flushPendingIo() {
        if (pendingIoTasks.isEmpty()) {
            return;
        }
        for (Map.Entry<String, ScheduledFuture<?>> entry : pendingIoTasks.entrySet()) {
            entry.getValue().cancel(false);
            Runnable r = pendingIoRunnables.get(entry.getKey());
            if (r != null) {
                IO_EXECUTOR.execute(r);
            }
        }
        pendingIoTasks.clear();
        pendingIoRunnables.clear();
    }

    /**
     * Schedule a debounced widget render task off the main thread.
     */
    static synchronized void scheduleRender(Runnable task, long delayMs) {
        if (pendingRenderTask != null) {
            pendingRenderTask.cancel(false);
        }
        if (delayMs <= 0) {
            pendingRenderTask = null;
            RENDER_EXECUTOR.execute(task);
        } else {
            pendingRenderTask = RENDER_EXECUTOR.schedule(() -> {
                synchronized (BackgroundExecutor.class) {
                    pendingRenderTask = null;
                }
                task.run();
            }, delayMs, TimeUnit.MILLISECONDS);
        }
    }
}
