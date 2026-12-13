package com.oozly.docproc;

import com.oozly.contracts.search.DistributedSearchContracts;
import com.oozly.docproc.api.DocumentMetadataInternalController;
import com.oozly.docproc.persistence.DocumentMetadataRepository;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class DocumentMetadataInternalControllerTest {

    @Test
    void shouldReturnEmptyMapWhenRequestOrDocIdsEmptyWithoutHittingDatabase() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DocumentMetadataRepository repo = new DocumentMetadataRepository(jdbc, new com.fasterxml.jackson.databind.ObjectMapper());
        DocumentMetadataInternalController controller = new DocumentMetadataInternalController(repo);

        var nullResp = controller.lookup(null).getBody();
        var blankResp = controller.lookup(new DistributedSearchContracts.DocumentMetadataLookupRequest(List.of(" ", ""))).getBody();

        assertThat(nullResp).isNotNull();
        assertThat(nullResp.items()).isEmpty();
        assertThat(blankResp).isNotNull();
        assertThat(blankResp.items()).isEmpty();
        verifyNoInteractions(jdbc);
    }

    @Test
    void shouldDelegateNonEmptyLookupToRepository() {
        DocumentMetadataRepository repo = mock(DocumentMetadataRepository.class);
        DocumentMetadataInternalController controller = new DocumentMetadataInternalController(repo);
        Instant now = Instant.parse("2026-12-12T10:00:00Z");

        org.mockito.Mockito.when(repo.findMetadataByDocIds(List.of("doc-1")))
                .thenReturn(Map.of("doc-1", new DistributedSearchContracts.DocumentMetadataItem(
                        "doc-1", "https://example.com/a", "example.com", "Desc", now)));

        var resp = controller.lookup(new DistributedSearchContracts.DocumentMetadataLookupRequest(List.of("doc-1"))).getBody();
        assertThat(resp).isNotNull();
        assertThat(resp.items()).containsKey("doc-1");
        assertThat(resp.items().get("doc-1").url()).isEqualTo("https://example.com/a");
        assertThat(resp.items().get("doc-1").domain()).isEqualTo("example.com");
    }
}
