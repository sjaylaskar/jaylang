/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.lang;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.locks.Lock;
import java.util.function.Supplier;

public final class JayThreads {
    private JayThreads() {
    }

    public static Thread spawn(Runnable task) {
        Thread thread = new Thread(task);
        thread.start();
        return thread;
    }

    public static Thread spawn(String name, Runnable task) {
        Thread thread = new Thread(task, name);
        thread.start();
        return thread;
    }

    public static Thread spawnVirtual(Runnable task) {
        return Thread.startVirtualThread(task);
    }

    public static ExecutorService fixedPool(int size) {
        return Executors.newFixedThreadPool(size);
    }

    public static ExecutorService cachedPool() {
        return Executors.newCachedThreadPool();
    }

    public static ExecutorService singlePool() {
        return Executors.newSingleThreadExecutor();
    }

    public static ExecutorService virtualPool() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }

    public static ScheduledExecutorService scheduledPool(int size) {
        return Executors.newScheduledThreadPool(size);
    }

    public static <T> CompletableFuture<T> async(Supplier<? extends T> supplier) {
        return CompletableFuture.supplyAsync(supplier::get);
    }

    public static CompletableFuture<Void> async(Runnable task) {
        return CompletableFuture.runAsync(task);
    }

    public static <T> CompletableFuture<T> async(Executor executor, Supplier<? extends T> supplier) {
        return CompletableFuture.supplyAsync(supplier::get, executor);
    }

    public static CompletableFuture<Void> async(Executor executor, Runnable task) {
        return CompletableFuture.runAsync(task, executor);
    }

    public static <T> T await(Future<T> future) {
        try {
            return future.get();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for future", ex);
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new IllegalStateException("Async task failed", cause);
        }
    }

    public static <T> T join(CompletableFuture<T> future) {
        return future.join();
    }

    public static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Sleep interrupted", ex);
        }
    }

    public static void lock(Lock lock, Runnable runnable) {
        lock.lock();
        try {
            runnable.run();
        } finally {
            lock.unlock();
        }
    }

    public static <T> T lock(Lock lock, Supplier<T> supplier) {
        lock.lock();
        try {
            return supplier.get();
        } finally {
            lock.unlock();
        }
    }
}
