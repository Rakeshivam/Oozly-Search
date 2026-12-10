package com.oozly.crawler.coordinator.api;

import com.oozly.crawler.coordinator.service.CoordinatorService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/internal/leases")
public class LeaseHeartbeatController {

    private final CoordinatorService coordinatorService;

    public LeaseHeartbeatController(CoordinatorService coordinatorService) {
        this.coordinatorService = coordinatorService;
    }

    @PostMapping("/{leaseToken}/heartbeat")
    public ResponseEntity<Map<String, Object>> heartbeat(@PathVariable String leaseToken) {
        boolean extended = coordinatorService.heartbeatLease(leaseToken);
        if (!extended) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("extended", false, "reason", "Lease expired or unknown"));
        }
        return ResponseEntity.ok(Map.of("extended", true));
    }
}
