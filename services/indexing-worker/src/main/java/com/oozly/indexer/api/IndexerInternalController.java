package com.oozly.indexer.api;

import com.oozly.contracts.events.SegmentBuiltEvent;
import com.oozly.indexer.service.ShardIndexingService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.Map;

@RestController
@RequestMapping("/internal/shards")
public class IndexerInternalController {

    private final ShardIndexingService indexingService;

    public IndexerInternalController(ShardIndexingService indexingService) {
        this.indexingService = indexingService;
    }

    @PostMapping("/{shardId}/flush")
    public ResponseEntity<Map<String, Object>> flushShard(@PathVariable int shardId) throws IOException {
        var built = indexingService.flushShard(shardId);
        return ResponseEntity.ok(Map.of(
                "flushed", built.isPresent(),
                "segmentId", built.map(SegmentBuiltEvent::segmentId).orElse("")
        ));
    }
}
