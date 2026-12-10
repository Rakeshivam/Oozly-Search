package com.oozly.crawler.fetcher.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.oozly.contracts.events.CrawlUrlScheduledEvent;
import com.oozly.contracts.events.KafkaTopics;
import com.oozly.contracts.identity.DocIdGenerator;
import com.oozly.contracts.identity.ShardRouter;
import com.oozly.crawler.core.fetch.HttpClient5Transport;
import com.oozly.crawler.core.fetch.RedirectingFetchExecutor;
import com.oozly.crawler.core.policy.CrawlScopePolicy;
import com.oozly.crawler.core.policy.RetryPolicy;
import com.oozly.crawler.core.security.DnsResolverPort;
import com.oozly.crawler.core.security.PinningDnsResolver;
import com.oozly.crawler.core.security.SsrfAddressValidator;
import com.oozly.crawler.fetcher.FetcherProperties;
import com.oozly.crawler.fetcher.politeness.HostConcurrencyCoordinator;
import com.oozly.crawler.fetcher.robots.RedisRobotsPolicyProvider;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.web.client.RestClient;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class FetcherWorkerControlledCrawlTest {

    @Test
    void shouldCrawlPermittedLocalTestServerRespectRobotsFollowRedirectsAndEmitPageFetchedEvent() throws Exception {
        AtomicInteger robotsRequests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = server.getAddress().getPort();

        server.createContext("/robots.txt", exchange -> {
            robotsRequests.incrementAndGet();
            byte[] body = """
                    User-agent: OozlyBot
                    Disallow: /private
                    Allow: /
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/plain; charset=UTF-8");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });

        server.createContext("/start", exchange -> {
            exchange.getResponseHeaders().add("Location", "/article");
            exchange.sendResponseHeaders(301, -1);
            exchange.close();
        });

        server.createContext("/article", exchange -> {
            byte[] body = """
                    <!DOCTYPE html>
                    <html lang="en">
                    <head><title>Permitted Crawled Page</title></head>
                    <body>
                      <main><h1>Hello Oozly</h1><p>Controlled website fetch.</p></main>
                      <a href="/next">Next Page</a>
                    </body>
                    </html>
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=UTF-8");
            exchange.getResponseHeaders().add("ETag", "\"v1\"");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();

        try {
            ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
            CrawlScopePolicy scopePolicy = new CrawlScopePolicy(
                    CrawlScopePolicy.DEFAULT_USER_AGENT,
                    CrawlScopePolicy.DEFAULT_AGENT_TOKEN,
                    Set.of("127.0.0.1"),
                    2, 100, 3, 1024 * 1024L,
                    Duration.ofSeconds(2), Duration.ofSeconds(5), Duration.ZERO, Duration.ofMinutes(10),
                    true
            );
            SsrfAddressValidator validator = new SsrfAddressValidator(true);
            PinningDnsResolver pinning = new PinningDnsResolver(DnsResolverPort.systemDns(), validator);

            try (HttpClient5Transport transport = new HttpClient5Transport(pinning, scopePolicy);
                 LeaseHeartbeatClient heartbeatClient = new LeaseHeartbeatClient(
                         RestClient.create("http://127.0.0.1:" + port),
                         new FetcherProperties(null, null, null, List.of("127.0.0.1"), 2, 100, 3, 1024 * 1024L,
                                 Duration.ofSeconds(2), Duration.ofSeconds(5), Duration.ZERO, Duration.ofMinutes(10),
                                 2, 3, Duration.ofSeconds(30), 16, true))) {

                RedisRobotsPolicyProvider robotsProvider = new RedisRobotsPolicyProvider(
                        transport, pinning, scopePolicy, mapper, null);
                RedirectingFetchExecutor executor = new RedirectingFetchExecutor(
                        transport, pinning, validator, robotsProvider, scopePolicy, RetryPolicy.defaults(), Clock.systemUTC());
                HostConcurrencyCoordinator concurrency = new HostConcurrencyCoordinator(
                        new FetcherProperties(null, null, null, List.of("127.0.0.1"), 2, 100, 3, 1024 * 1024L,
                                Duration.ofSeconds(2), Duration.ofSeconds(5), Duration.ZERO, Duration.ofMinutes(10),
                                2, 3, Duration.ofSeconds(30), 16, true),
                        null
                );

                @SuppressWarnings("unchecked")
                KafkaTemplate<String, String> kafkaTemplate = mock(KafkaTemplate.class);
                FetcherPipelineService pipeline = new FetcherPipelineService(
                        executor, robotsProvider, concurrency, heartbeatClient,
                        ShardRouter.defaultRouter(), kafkaTemplate, mapper, Clock.systemUTC());

                String startUrl = "http://127.0.0.1:" + port + "/start";
                pipeline.processScheduledUrl(new CrawlUrlScheduledEvent(
                        DocIdGenerator.fromCanonicalUrl(startUrl),
                        startUrl,
                        "127.0.0.1",
                        0,
                        0,
                        "lease-1",
                        java.time.Instant.now().plusSeconds(30),
                        null,
                        null,
                        "trace-e2e"
                ));

                // Second blocked URL on same host uses cached robots.txt (robotsRequests stays 1) and is blocked.
                String blockedUrl = "http://127.0.0.1:" + port + "/private/secret";
                pipeline.processScheduledUrl(new CrawlUrlScheduledEvent(
                        DocIdGenerator.fromCanonicalUrl(blockedUrl),
                        blockedUrl,
                        "127.0.0.1",
                        0,
                        0,
                        "lease-2",
                        java.time.Instant.now().plusSeconds(30),
                        null,
                        null,
                        "trace-e2e-2"
                ));

                assertThat(robotsRequests.get()).isEqualTo(1);

                ArgumentCaptor<String> pageCaptor = ArgumentCaptor.forClass(String.class);
                verify(kafkaTemplate, times(1)).send(eq(KafkaTopics.DOC_PAGE_FETCHED), anyString(), pageCaptor.capture());

                JsonNode envelope = mapper.readTree(pageCaptor.getValue());
                JsonNode payload = envelope.get("payload");
                assertThat(payload.get("canonicalUrl").asText()).isEqualTo(startUrl);
                assertThat(payload.get("finalUrl").asText()).isEqualTo("http://127.0.0.1:" + port + "/article");
                assertThat(payload.get("httpStatus").asInt()).isEqualTo(200);
                assertThat(payload.get("rawHtml").asText()).contains("Hello Oozly");
            }
        } finally {
            server.stop(0);
        }
    }
}
