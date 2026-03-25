/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.lang;

import java.util.Deque;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

public final class JayConcurrent {
    private JayConcurrent() {
    }

    public static <K, V> ConcurrentMap<K, V> concurrentMap() {
        return new ConcurrentHashMap<>();
    }

    public static <T> Set<T> concurrentSet() {
        return ConcurrentHashMap.newKeySet();
    }

    public static <T> CopyOnWriteArrayList<T> copyOnWriteList() {
        return new CopyOnWriteArrayList<>();
    }

    public static <T> Queue<T> queue() {
        return new ConcurrentLinkedQueue<>();
    }

    public static <T> Deque<T> deque() {
        return new ConcurrentLinkedDeque<>();
    }

    public static <T> BlockingQueue<T> blockingQueue() {
        return new LinkedBlockingQueue<>();
    }

    public static AtomicInteger atomicInt(int value) {
        return new AtomicInteger(value);
    }

    public static AtomicLong atomicLong(long value) {
        return new AtomicLong(value);
    }

    public static AtomicBoolean atomicBool(boolean value) {
        return new AtomicBoolean(value);
    }

    public static <T> AtomicReference<T> atomicRef(T value) {
        return new AtomicReference<>(value);
    }

    public static ReentrantLock reentrantLock() {
        return new ReentrantLock();
    }

    public static ReentrantReadWriteLock readWriteLock() {
        return new ReentrantReadWriteLock();
    }
}
