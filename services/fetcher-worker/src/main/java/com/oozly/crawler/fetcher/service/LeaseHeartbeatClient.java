package com.oozly.crawler.fetcher.service;

import com.oozly.crawler.fetcher.FetcherProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

@Component
public class LeaseHeartbeatClient implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(LeaseHeartbeatClient.class);

    private final RestClient coordinatorClient;
    private final long heartbeatMillis;
    private final ScheduledExecutorService scheduler;

    public LeaseHeartbeatClient(RestClient coordinatorClient, FetcherProperties properties) {
        this.coordinatorClient = coordinatorClient;
        this.heartbeatMillis = Math.max(500L, properties.heartbeatInterval().toMillis());
        this.scheduler = Executors.newScheduledThreadPool(2, r -> {
            Thread t = new Thread(r, "oozly-lease-heartbeat");
            t.setDaemon(true);
            return t;
        });
    }

    public AutoCloseable startHeartbeat(String leaseToken) {
        if (leaseToken == null || leaseToken.isBlank()) {
            return () -> {
            };
        }
        ScheduledFuture<?> future = scheduler.scheduleAtFixedRate(() -> {
            try {
                coordinatorClient.post()
                        .uri("/internal/leases/{leaseToken}/heartbeat", leaseToken)
                        .retrieve()
                        .toBodilessEntity();
            } catch (Exception ex) {
                log.debug("Lease heartbeat failed for token {}: {}", leaseToken, ex.getMessage());
            }
        }, heartbeatMillis, heartbeatMillis, TimeUnit.MILLISECONDS);

        return () -> future.cancel(false);
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
    }
}
