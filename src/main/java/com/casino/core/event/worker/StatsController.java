package com.casino.core.event.worker;

import com.casino.core.controller.SessionAccountHelper;
import com.casino.core.event.worker.dto.AccountStatsSummaryResponse;
import com.casino.core.event.worker.dto.PlayerStatsDto;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.SessionAttribute;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.UUID;

/**
 * REST endpoint exposing session-scoped aggregated player statistics.
 */
@RestController
@RequestMapping("/api/stats")
public class StatsController {

    private static final BigDecimal ZERO_MONEY = BigDecimal.ZERO.setScale(4, RoundingMode.HALF_EVEN);

    private final StatsWorkerService statsWorkerService;

    public StatsController(StatsWorkerService statsWorkerService) {
        this.statsWorkerService = statsWorkerService;
    }

    @GetMapping("/me")
    public ResponseEntity<AccountStatsSummaryResponse> getMyStats(
            @SessionAttribute(name = "account_id", required = false) String accountIdStr) {

        UUID accountId = SessionAccountHelper.parseAccountId(accountIdStr);
        if (accountId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        List<PlayerStats> statsList = statsWorkerService.getStatsForAccount(accountId);
        if (statsList == null || statsList.isEmpty()) {
            return ResponseEntity.ok(new AccountStatsSummaryResponse(
                    accountId,
                    0L,
                    0L,
                    ZERO_MONEY,
                    ZERO_MONEY,
                    ZERO_MONEY,
                    ZERO_MONEY,
                    List.of()
            ));
        }

        long totalBets = 0L;
        long totalWins = 0L;
        BigDecimal totalWagered = ZERO_MONEY;
        BigDecimal totalPayout = ZERO_MONEY;
        BigDecimal netProfit = ZERO_MONEY;
        BigDecimal biggestPayout = ZERO_MONEY;

        for (PlayerStats stats : statsList) {
            totalBets += stats.getTotalBets();
            totalWins += stats.getTotalWins();
            totalWagered = totalWagered.add(nullSafeMoney(stats.getTotalWagered()));
            totalPayout = totalPayout.add(nullSafeMoney(stats.getTotalPayout()));
            netProfit = netProfit.add(nullSafeMoney(stats.getNetProfit()));

            BigDecimal gameBiggest = nullSafeMoney(stats.getBiggestPayout());
            if (gameBiggest.compareTo(biggestPayout) > 0) {
                biggestPayout = gameBiggest;
            }
        }

        List<PlayerStatsDto> byGame = statsList.stream()
                .map(PlayerStatsDto::from)
                .toList();

        return ResponseEntity.ok(new AccountStatsSummaryResponse(
                accountId,
                totalBets,
                totalWins,
                totalWagered.setScale(4, RoundingMode.HALF_EVEN),
                totalPayout.setScale(4, RoundingMode.HALF_EVEN),
                netProfit.setScale(4, RoundingMode.HALF_EVEN),
                biggestPayout.setScale(4, RoundingMode.HALF_EVEN),
                byGame
        ));
    }

    private static BigDecimal nullSafeMoney(BigDecimal value) {
        return value != null ? value : ZERO_MONEY;
    }
}
