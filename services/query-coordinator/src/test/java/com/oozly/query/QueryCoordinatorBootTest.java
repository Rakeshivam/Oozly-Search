package com.oozly.query;

import com.oozly.query.api.SearchController;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "oozly.query.live-discovery-enabled=false"
})
class QueryCoordinatorBootTest {

    @Autowired
    private QueryCoordinatorProperties properties;

    @Autowired
    private SearchController searchController;

    @Test
    void shouldBindConfigurationPropertiesAndWireSpringContext() {
        assertThat(properties).isNotNull();
        assertThat(properties.logicalShards()).isEqualTo(3);
        assertThat(properties.documentProcessorBaseUrl()).isEqualTo("http://localhost:8083");
        assertThat(searchController).isNotNull();
    }
}
