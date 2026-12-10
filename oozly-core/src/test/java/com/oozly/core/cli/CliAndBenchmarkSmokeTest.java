package com.oozly.core.cli;

import com.oozly.core.bench.InMemoryIndexBenchmark;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class CliAndBenchmarkSmokeTest {

    @Test
    void shouldExecuteCliDemoAndProduceSearchResults() {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(buffer, true, StandardCharsets.UTF_8);

        new OozlySearchCliDemo().runDemo(out);

        String output = buffer.toString(StandardCharsets.UTF_8);
        assertThat(output).contains("Oozly Search Local Engine Demo");
        assertThat(output).contains("oozly-1");
        assertThat(output).contains("Query: [\"inverted index\"]");
    }

    @Test
    void shouldRunBenchmarkHarnessAndReturnMeasuredMetrics() {
        InMemoryIndexBenchmark.BenchmarkReport report = new InMemoryIndexBenchmark().run(500, 40, 50, 7L);

        assertThat(report.indexedDocs()).isEqualTo(500);
        assertThat(report.bodyTotalTokens()).isEqualTo(20_000L);
        assertThat(report.docsPerSecond()).isGreaterThan(0.0);
        assertThat(report.queryP50Nanos()).isGreaterThanOrEqualTo(0L);
    }
}
