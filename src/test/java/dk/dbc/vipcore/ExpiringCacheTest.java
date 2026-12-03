package dk.dbc.vipcore;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;

class ExpiringCacheTest {

    @Test
    void returnsValueUntilExpired() {
        final AtomicLong clock = new AtomicLong(0);
        final ExpiringCache<String, String> cache = new ExpiringCache<>(10, TimeUnit.NANOSECONDS, clock::get);

        cache.put("a", "A");
        assertThat(cache.get("a"), is("A"));

        clock.set(9);
        assertThat(cache.get("a"), is("A"));

        clock.set(10);
        assertThat(cache.get("a"), nullValue());
        assertThat(cache.size(), is(0));
    }

    @Test
    void putRefreshesExpiry() {
        final AtomicLong clock = new AtomicLong(0);
        final ExpiringCache<String, String> cache = new ExpiringCache<>(10, TimeUnit.NANOSECONDS, clock::get);

        cache.put("a", "A");
        clock.set(8);
        cache.put("a", "B");
        clock.set(15);
        assertThat(cache.get("a"), is("B"));
    }

    @Test
    void expiredEntriesAreSweptOnPut() {
        final AtomicLong clock = new AtomicLong(0);
        final ExpiringCache<String, String> cache = new ExpiringCache<>(10, TimeUnit.NANOSECONDS, clock::get);

        cache.put("a", "A");
        cache.put("b", "B");
        clock.set(20);
        cache.put("c", "C");

        assertThat(cache.size(), is(1));
        assertThat(cache.get("c"), is("C"));
    }

    @Test
    void nullValueIsNotCached() {
        final ExpiringCache<String, String> cache = new ExpiringCache<>(1, TimeUnit.HOURS);

        cache.put("a", null);
        assertThat(cache.get("a"), nullValue());
        assertThat(cache.size(), is(0));
    }

    @Test
    void removeAndClear() {
        final ExpiringCache<String, String> cache = new ExpiringCache<>(1, TimeUnit.HOURS);

        cache.put("a", "A");
        cache.put("b", "B");
        cache.remove("a");
        assertThat(cache.get("a"), nullValue());
        assertThat(cache.get("b"), is("B"));

        cache.clear();
        assertThat(cache.size(), is(0));
    }

    /*
     * Many threads doing get/put on overlapping keys while entries keep expiring.
     * With the old PassiveExpiringMap this can corrupt the backing HashMap and hang threads.
     */
    @Test
    void concurrentAccessWithConstantExpiry() throws Exception {
        final ExpiringCache<String, Integer> cache = new ExpiringCache<>(1, TimeUnit.MILLISECONDS);
        final int threads = 32;
        final ExecutorService executor = Executors.newFixedThreadPool(threads);
        final CountDownLatch start = new CountDownLatch(1);
        try {
            final List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                futures.add(executor.submit(() -> {
                    start.await();
                    final ThreadLocalRandom random = ThreadLocalRandom.current();
                    for (int i = 0; i < 200_000; i++) {
                        final int k = random.nextInt(64);
                        final String key = Integer.toString(k);
                        final Integer value = cache.get(key);
                        if (value != null && value != k) {
                            throw new AssertionError("Wrong value " + value + " for key " + key);
                        }
                        if (value == null) {
                            cache.put(key, k);
                        }
                        if (random.nextInt(100) == 0) {
                            cache.remove(key);
                        }
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get(60, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
        }
    }
}
