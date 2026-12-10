package com.oozly.crawler.fetcher.politeness;

import com.oozly.crawler.fetcher.FetcherProperties;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class HostConcurrencyCoordinatorTest {

    @Test
    void shouldEnforcePerHostMaxConcurrencyAcrossConcurrentWorkers() throws Exception {
        FetcherProperties props = new FetcherProperties(
                "http://localhost:8081", null, null, List.of(),
                2, 100, 3, 1024 * 1024L,
                Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ZERO, Duration.ofMinutes(5),
                2, 3, Duration.ofSeconds(5), 16, false
        );
        HostConcurrencyCoordinator coordinator = new HostConcurrencyCoordinator(props, null);

        AtomicInteger inflight = new AtomicInteger();
        AtomicInteger maxObserved = new AtomicInteger();
        AtomicInteger acquiredCount = new AtomicInteger();

        ExecutorService pool = Executors.newFixedThreadPool(6);
        List<Callable<Void>> tasks = java.util.Collections.nCopies(6, () -> {
            HostConcurrencyCoordinator.HostPermit permit = coordinator.tryAcquire("docs.example.org", Duration.ZERO);
            if (permit != null) {
                try (permit) {
                    acquiredCount.incrementAndGet();
                    int current = inflight.incrementAndGet();
                    maxObserved.accumulateAndGet(current, Math::max);
                    Thread.sleep(60);
                    inflight.decrementAndGet();
                }
            }
            return null;
        });

        List<Future<Void>> futures = pool.invokeAll(tasks);
        for (Future<Void> future : futures) {
            future.get();
        }
        pool.shutdown();

        assertThat(acquiredCount.get()).isGreaterThanOrEqualTo(2);
        assertThat(maxObserved.get()).isLessThanOrEqualTo(2);
    }
}
