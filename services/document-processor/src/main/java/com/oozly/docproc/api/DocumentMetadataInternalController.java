package com.oozly.docproc.api;

import com.oozly.contracts.search.DistributedSearchContracts;
import com.oozly.docproc.persistence.DocumentMetadataRepository;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Internal batch lookup API for resolving canonical URLs, domains, and publication timestamps
 * for Oozly-indexed documents.
 */
@RestController
@RequestMapping("/internal/documents/metadata")
public class DocumentMetadataInternalController {

    private final DocumentMetadataRepository repository;

    public DocumentMetadataInternalController(DocumentMetadataRepository repository) {
        this.repository = repository;
    }

    @PostMapping("/lookup")
    public ResponseEntity<DistributedSearchContracts.DocumentMetadataLookupResponse> lookup(
            @RequestBody DistributedSearchContracts.DocumentMetadataLookupRequest request
    ) {
        Map<String, DistributedSearchContracts.DocumentMetadataItem> items =
                request == null ? Map.of() : repository.findMetadataByDocIds(request.docIds());
        return ResponseEntity.ok(new DistributedSearchContracts.DocumentMetadataLookupResponse(items));
    }
}
