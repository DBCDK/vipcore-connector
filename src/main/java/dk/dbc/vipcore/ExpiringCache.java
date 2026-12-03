package dk.dbc.vipcore;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * Thread-safe cache where each entry expires a fixed time after it was put.
 * <p>
 * This replaces commons-collections4 {@code PassiveExpiringMap}, which is backed by a plain
 * {@link java.util.HashMap} and is not thread-safe. The connectors are typically shared between
 * all request threads (e.g. produced as {@code @ApplicationScoped}), and concurrent get/put/remove
 * on {@code PassiveExpiringMap} can corrupt the underlying HashMap so that threads spin forever.
 * <p>
 * Expired entries are removed lazily: an expired entry is removed when it is looked up, and all
 * expired entries are swept at most once per time-to-live period when new values are put.
 * Null keys and null values are not supported; putting a null value is a no-op.
 */
public class ExpiringCache<K, V> {
    private record Entry<V>(V value, long expiresAtNanos) {}

    private final ConcurrentMap<K, Entry<V>> map = new ConcurrentHashMap<>();
    private final long timeToLiveNanos;
    private final LongSupplier nanoClock;
    private final AtomicLong nextSweepNanos;

    public ExpiringCache(long timeToLive, TimeUnit timeUnit) {
        this(timeToLive, timeUnit, System::nanoTime);
    }

    ExpiringCache(long timeToLive, TimeUnit timeUnit, LongSupplier nanoClock) {
        if (timeToLive < 0) {
            throw new IllegalArgumentException("timeToLive must not be negative");
        }
        this.timeToLiveNanos = timeUnit.toNanos(timeToLive);
        this.nanoClock = Objects.requireNonNull(nanoClock);
        this.nextSweepNanos = new AtomicLong(nanoClock.getAsLong() + timeToLiveNanos);
    }

    /**
     * @return the cached value, or null if there is no value or it has expired
     */
    public V get(K key) {
        final Entry<V> entry = map.get(key);
        if (entry == null) {
            return null;
        }
        if (isExpired(entry, nanoClock.getAsLong())) {
            // Only remove this exact entry, so a fresh value put concurrently by another thread is kept
            map.remove(key, entry);
            return null;
        }
        return entry.value();
    }

    public void put(K key, V value) {
        Objects.requireNonNull(key, "key");
        if (value == null) {
            return;
        }
        final long now = nanoClock.getAsLong();
        map.put(key, new Entry<>(value, now + timeToLiveNanos));
        sweepIfDue(now);
    }

    public void remove(K key) {
        map.remove(key);
    }

    public void clear() {
        map.clear();
    }

    /**
     * @return number of entries currently held, possibly including expired entries not yet removed
     */
    public int size() {
        return map.size();
    }

    private void sweepIfDue(long now) {
        final long next = nextSweepNanos.get();
        // Only one thread performs a given sweep
        if (now - next >= 0 && nextSweepNanos.compareAndSet(next, now + timeToLiveNanos)) {
            map.entrySet().removeIf(e -> isExpired(e.getValue(), now));
        }
    }

    private static boolean isExpired(Entry<?> entry, long now) {
        // Overflow-safe comparison as recommended for System.nanoTime()
        return now - entry.expiresAtNanos() >= 0;
    }
}
