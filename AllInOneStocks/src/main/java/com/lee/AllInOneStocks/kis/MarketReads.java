package com.lee.AllInOneStocks.kis;

import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.*;
import java.util.function.Supplier;

/** A single worker shares the existing session-wide wire budget. No catalog/list prefetch. */
final class MarketReads {
    enum Kind { SNAPSHOT, DAILY, MINUTE, INFORMATION }
    record Key(String environment, String market, String code, Kind kind, LocalDate day) {}
    private record Entry(Map<String,Object> value, long expires) {}
    private record Job(Key key, long order, long deadline, Supplier<Map<String,Object>> loader,
                       CompletableFuture<Map<String,Object>> result) {}
    private final LinkedHashMap<Key,Entry> cache = new LinkedHashMap<>(64, .75f, true);
    private final Map<Key,Job> pending = new HashMap<>();
    private final java.util.PriorityQueue<Job> queue = new java.util.PriorityQueue<>(
        Comparator.<Job>comparingInt(j -> j.key.kind == Kind.SNAPSHOT ? 0 : j.key.kind == Kind.INFORMATION ? 2 : 1).thenComparingLong(Job::order));
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        var t = new Thread(r, "kis-detail-reads"); t.setDaemon(true); return t;
    });
    private final long timeoutNanos;
    private long hits, misses, joined, rejected, highWater;
    private boolean running, closed;

    MarketReads() { this(Duration.ofSeconds(25)); }
    MarketReads(Duration timeout) { timeoutNanos = timeout.toNanos(); }

    Map<String,Object> get(Key key, Supplier<Map<String,Object>> loader) {
        Job job;
        synchronized (this) {
            if (closed) throw new KisTransport.Failure("SESSION_ENDED");
            long now = System.nanoTime();
            var hit = cache.get(key);
            if (hit != null && now < hit.expires) { hits++; return hit.value; }
            cache.remove(key);
            job = pending.get(key);
            if (job == null) {
                if (key.kind == Kind.INFORMATION && pending.size() >= 3 || pending.size() >= 8 || key.kind != Kind.SNAPSHOT && pending.size() >= 6) {
                    rejected++; throw new KisTransport.Failure("QUEUE_FULL");
                }
                job = new Job(key, ++misses, now + timeoutNanos, loader, new CompletableFuture<>());
                pending.put(key, job); queue.add(job); highWater = Math.max(highWater, queue.size());
                if (!running) { running = true; worker.execute(this::drain); }
            } else joined++;
        }
        try {
            return job.result.get(Math.max(0, job.deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); throw new KisTransport.Failure("INTERRUPTED");
        } catch (TimeoutException e) {
            throw new KisTransport.Failure("READ_TIMEOUT");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException failure) throw failure;
            throw new KisTransport.Failure("READ_FAILED");
        }
    }
    private void drain() {
        for (;;) {
            Job job;
            synchronized (this) {
                job = queue.poll();
                if (job == null) { running = false; return; }
            }
            try {
                if (System.nanoTime() >= job.deadline) throw new KisTransport.Failure("READ_TIMEOUT");
                var value = job.loader.get();
                synchronized (this) {
                    if (closed || System.nanoTime() >= job.deadline) throw new KisTransport.Failure("READ_TIMEOUT");
                    cache.put(job.key, new Entry(value, System.nanoTime() + TimeUnit.SECONDS.toNanos(
                        job.key.kind == Kind.SNAPSHOT ? 5 : job.key.kind == Kind.INFORMATION ? 120 : 60)));
                    if (cache.size() > 64) cache.remove(cache.keySet().iterator().next());
                    job.result.complete(value);
                }
            } catch (RuntimeException failure) { job.result.completeExceptionally(failure); }
            finally { synchronized (this) { pending.remove(job.key, job); } }
        }
    }
    synchronized Map<String,Long> counters() {
        return Map.of("hit",hits,"miss",misses,"joined",joined,"rejected",rejected,
            "maxQueue",highWater,"entries",(long)cache.size(),"pending",(long)pending.size());
    }
    @PreDestroy synchronized void close() {
        closed = true;
        for (var job : pending.values()) job.result.completeExceptionally(new KisTransport.Failure("SESSION_ENDED"));
        pending.clear(); queue.clear(); cache.clear(); worker.shutdownNow();
    }
}
