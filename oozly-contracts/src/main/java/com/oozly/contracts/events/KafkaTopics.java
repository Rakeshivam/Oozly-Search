package com.oozly.contracts.events;

/**
 * Canonical Kafka topic, retry topic, and dead-letter topic names for Oozly Search.
 */
public final class KafkaTopics {

    public static final String CRAWL_URL_SCHEDULED = "crawl.url.scheduled";
    public static final String CRAWL_URL_SCHEDULED_DLQ = "crawl.url.scheduled.dlq";

    public static final String CRAWL_LINKS_DISCOVERED = "crawl.links.discovered";
    public static final String CRAWL_LINKS_DISCOVERED_DLQ = "crawl.links.discovered.dlq";

    public static final String CRAWL_FETCH_OUTCOME = "crawl.fetch.outcome";
    public static final String CRAWL_FETCH_OUTCOME_DLQ = "crawl.fetch.outcome.dlq";

    public static final String DOC_PAGE_FETCHED = "doc.page.fetched";
    public static final String DOC_PAGE_FETCHED_DLQ = "doc.page.fetched.dlq";

    public static final String DOC_PROCESSED = "doc.processed";
    public static final String DOC_PROCESSED_DLQ = "doc.processed.dlq";

    public static final String INDEX_SEGMENT_BUILT = "index.segment.built";
    public static final String INDEX_SEGMENT_BUILT_DLQ = "index.segment.built.dlq";

    public static final String INDEX_GENERATION_PUBLISHED = "index.generation.published";
    public static final String INDEX_REPLAY_REQUESTED = "index.replay.requested";

    private KafkaTopics() {
    }

    public static String retryTopic(String baseTopic, int attempt) {
        return baseTopic + ".retry." + attempt;
    }

    public static String dlqTopic(String baseTopic) {
        return baseTopic + ".dlq";
    }
}
