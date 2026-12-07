package com.casino.core.event.worker;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Public REST endpoint for querying top-N player leaderboards.
 */
@RestController
@RequestMapping("/api/leaderboard")
public class LeaderboardController {

    private final LeaderboardQueryService leaderboardQueryService;

    public LeaderboardController(LeaderboardQueryService leaderboardQueryService) {
        this.leaderboardQueryService = leaderboardQueryService;
    }

    @GetMapping
    public ResponseEntity<List<LeaderboardEntryDto>> getLeaderboard(
            @RequestParam(defaultValue = "NET_PROFIT") LeaderboardMetric metric,
            @RequestParam(defaultValue = "10") int limit) {

        return ResponseEntity.ok(leaderboardQueryService.getTopLeaderboard(metric, limit));
    }
}
