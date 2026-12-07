package com.casino.core.fairness;

import com.casino.core.controller.SessionAccountHelper;
import com.casino.core.fairness.dto.ClientSeedUpdateRequest;
import com.casino.core.fairness.dto.SeedResponse;
import com.casino.core.fairness.dto.SeedRotateRequest;
import com.casino.core.fairness.dto.SeedRotationResponse;
import com.casino.core.fairness.dto.VerificationResponse;
import com.casino.core.game.GameType;
import com.casino.core.game.card.ProvablyFairDeckService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.SessionAttribute;

import java.util.UUID;

/**
 * REST endpoints for provably fair seed management and public stateless outcome verification.
 */
@RestController
@RequestMapping("/api/fairness")
public class FairnessController {

    private final SeedService seedService;
    private final ProvablyFairService provablyFairService;
    private final ProvablyFairDeckService provablyFairDeckService;

    public FairnessController(SeedService seedService,
                              ProvablyFairService provablyFairService,
                              ProvablyFairDeckService provablyFairDeckService) {
        this.seedService = seedService;
        this.provablyFairService = provablyFairService;
        this.provablyFairDeckService = provablyFairDeckService;
    }

    @GetMapping("/seeds/active")
    public ResponseEntity<SeedResponse> getActiveSeed(
            @SessionAttribute(name = "account_id", required = false) String accountIdStr) {
        UUID accountId = SessionAccountHelper.parseAccountId(accountIdStr);
        if (accountId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(seedService.getOrCreateActiveSeed(accountId));
    }

    @PostMapping("/seeds/rotate")
    public ResponseEntity<SeedRotationResponse> rotateSeed(
            @SessionAttribute(name = "account_id", required = false) String accountIdStr,
            @Valid @RequestBody(required = false) SeedRotateRequest request) {
        UUID accountId = SessionAccountHelper.parseAccountId(accountIdStr);
        if (accountId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        String nextClientSeed = request != null ? request.nextClientSeed() : null;
        return ResponseEntity.ok(seedService.rotateSeed(accountId, nextClientSeed));
    }

    @PutMapping("/seeds/client")
    public ResponseEntity<SeedResponse> updateClientSeed(
            @SessionAttribute(name = "account_id", required = false) String accountIdStr,
            @Valid @RequestBody ClientSeedUpdateRequest request) {
        UUID accountId = SessionAccountHelper.parseAccountId(accountIdStr);
        if (accountId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(seedService.updateClientSeed(accountId, request.clientSeed()));
    }

    @GetMapping("/verify")
    public ResponseEntity<VerificationResponse> verify(
            @RequestParam(defaultValue = "DICE") GameType gameType,
            @RequestParam String serverSeed,
            @RequestParam String clientSeed,
            @RequestParam long nonce) {
        String serverSeedHash = provablyFairService.hashSeed(serverSeed);
        String hmacHex = provablyFairService.computeHmacHex(serverSeed, clientSeed, nonce);

        VerificationResponse response = switch (gameType) {
            case DICE -> new VerificationResponse(
                    GameType.DICE,
                    serverSeedHash,
                    hmacHex,
                    provablyFairService.deriveDiceRoll(hmacHex)
            );
            case BLACKJACK -> new VerificationResponse(
                    GameType.BLACKJACK,
                    serverSeedHash,
                    hmacHex,
                    null,
                    provablyFairDeckService.shuffleDeckCodes(serverSeed, clientSeed, nonce)
            );
            default -> throw new IllegalArgumentException(
                    "Verification is not yet supported for gameType: " + gameType
            );
        };

        return ResponseEntity.ok(response);
    }
}
