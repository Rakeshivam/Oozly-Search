package com.oozly.query.api;

import com.oozly.contracts.search.DistributedSearchContracts;
import com.oozly.query.service.QueryAnalyticsService;
import com.oozly.query.service.QueryCoordinatorService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClientException;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/search")
public class SearchController {

    private final QueryCoordinatorService coordinatorService;
    private final QueryAnalyticsService analyticsService;

    public SearchController(
            QueryCoordinatorService coordinatorService,
            QueryAnalyticsService analyticsService
    ) {
        this.coordinatorService = coordinatorService;
        this.analyticsService = analyticsService;
    }

    @GetMapping
    public ResponseEntity<DistributedSearchContracts.DistributedSearchResponse> search(
            @RequestParam("q") String query,
            @RequestParam(defaultValue = "-1") int topK,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int pageSize,
            @RequestParam(required = false) String domain,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant dateFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant dateTo,
            @RequestParam(defaultValue = "FULL_COMPOSITE") String profile,
            @RequestParam(defaultValue = "ALLOW_PARTIAL") DistributedSearchContracts.PartialFailurePolicy partialPolicy,
            @RequestParam(required = false) Long timeoutMs,
            @RequestParam(defaultValue = "false") boolean explain,
            @RequestHeader(value = "X-Query-Id", required = false) String queryId
    ) {
        Duration timeoutOverride = timeoutMs != null ? Duration.ofMillis(timeoutMs) : null;
        return ResponseEntity.ok(coordinatorService.executeSearch(
                queryId,
                query,
                topK,
                page,
                pageSize,
                domain,
                dateFrom,
                dateTo,
                profile,
                partialPolicy,
                timeoutOverride,
                explain
        ));
    }

    @GetMapping("/suggest")
    public ResponseEntity<DistributedSearchContracts.SuggestResponse> suggest(
            @RequestParam(value = "q", defaultValue = "") String prefix,
            @RequestParam(defaultValue = "8") int limit
    ) {
        return ResponseEntity.ok(analyticsService.suggest(prefix, limit));
    }

    @DeleteMapping("/{queryId}")
    public ResponseEntity<Map<String, Object>> cancel(@PathVariable String queryId) {
        boolean cancelled = coordinatorService.cancelQuery(queryId);
        return ResponseEntity.ok(Map.of("queryId", queryId, "cancelled", cancelled));
    }

    @ExceptionHandler(QueryCoordinatorService.PartialFailurePolicyViolationException.class)
    public ResponseEntity<Map<String, Object>> onPartialPolicyViolation(
            QueryCoordinatorService.PartialFailurePolicyViolationException ex) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of("error", "PARTIAL_FAILURE_POLICY_VIOLATION", "message", ex.getMessage()));
    }

    @ExceptionHandler(QueryCoordinatorService.QueryCancelledByClientException.class)
    public ResponseEntity<Map<String, Object>> onClientCancel(
            QueryCoordinatorService.QueryCancelledByClientException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(Map.of("cancelled", true, "message", ex.getMessage()));
    }

    @ExceptionHandler(RestClientException.class)
    public ResponseEntity<Map<String, Object>> onDownstreamServiceError(RestClientException ex) {
        String details = ex.getMessage() != null ? ex.getMessage() : "Downstream cluster dependency unreachable";
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of(
                        "error", "CLUSTER_DEPENDENCY_UNAVAILABLE",
                        "message", "Query Coordinator could not reach Index Manager or Ranking Service: " + details
                ));
    }
}
