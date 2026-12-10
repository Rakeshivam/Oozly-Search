package com.oozly.query.api;

import com.oozly.contracts.search.DistributedSearchContracts;
import com.oozly.query.service.QueryAnalyticsService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Exposes read-only query latency, zero-result telemetry, and profile distribution for Oozly Studio.
 */
@RestController
@RequestMapping("/api/v1/admin")
public class QueryAdminController {

    private final QueryAnalyticsService analyticsService;

    public QueryAdminController(QueryAnalyticsService analyticsService) {
        this.analyticsService = analyticsService;
    }

    @GetMapping("/analytics")
    public ResponseEntity<DistributedSearchContracts.QueryAnalyticsResponse> analytics() {
        return ResponseEntity.ok(analyticsService.snapshot());
    }
}
