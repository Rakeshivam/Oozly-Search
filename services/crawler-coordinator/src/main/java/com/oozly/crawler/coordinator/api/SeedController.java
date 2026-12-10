package com.oozly.crawler.coordinator.api;

import com.oozly.crawler.coordinator.service.CoordinatorService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1")
public class SeedController {

    private final CoordinatorService coordinatorService;

    public SeedController(CoordinatorService coordinatorService) {
        this.coordinatorService = coordinatorService;
    }

    @PostMapping("/seeds")
    public ResponseEntity<CoordinatorService.SeedIngestionResult> ingestSeeds(@Valid @RequestBody SeedRequest request) {
        int priority = request.priority() == null ? 100 : request.priority();
        return ResponseEntity.ok(coordinatorService.ingestSeeds(request.urls(), priority));
    }

    @GetMapping("/admin/frontier/stats")
    public ResponseEntity<Map<String, Long>> stats() {
        return ResponseEntity.ok(coordinatorService.frontierStats());
    }

    @GetMapping("/admin/frontier/overview")
    public ResponseEntity<CoordinatorService.CrawlerOverview> overview() {
        return ResponseEntity.ok(coordinatorService.crawlerOverview());
    }

    public record SeedRequest(@NotEmpty List<String> urls, Integer priority) {
    }
}
