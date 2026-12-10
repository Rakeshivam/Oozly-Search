package com.oozly.contracts.identity;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ShardRouterTest {

    @Test
    void shouldGenerateDeterministicDocIdAndShardAssignment() {
        String docId1 = DocIdGenerator.fromCanonicalUrl("https://example.com/docs/search");
        String docId2 = DocIdGenerator.fromCanonicalUrl("https://example.com/docs/search");

        assertThat(docId1).hasSize(64).isEqualTo(docId2);

        ShardRouter router = ShardRouter.defaultRouter();
        int shard = router.shardFor(docId1);
        assertThat(shard).isBetween(0, ShardRouter.DEFAULT_LOGICAL_SHARDS - 1);
        assertThat(router.shardFor(docId1)).isEqualTo(shard);
    }

    @Test
    void shouldRejectInvalidInputs() {
        assertThatThrownBy(() -> DocIdGenerator.fromCanonicalUrl(" "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ShardRouter(0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
