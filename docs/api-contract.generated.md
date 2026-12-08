# CasinoCore Generated API & Data-Exchange Contract

_Generated deterministically from live Spring MVC, STOMP, and Servlet Filter registries._

## 1. Registered Security & Observability Filters
- `CorrelationIdFilter` (order `-2147483638`)
- `MetricsFilter` (order `-2147483628`)
- `RateLimitFilter` (order `-2147483618`)

## 2. REST Endpoints (22)

| Methods | Path | Handler | Parameters | Response |
| :--- | :--- | :--- | :--- | :--- |
| `[GET]` | `[/api/admin/dlq]` | `AdminDashboardController.getDlqEvents` | `[{kind=header, name=X-Admin-Key, required=false, type=String}, {kind=query, name=null, required=true, defaultValue=0, type=int}, {kind=query, name=null, required=true, defaultValue=20, type=int}]` | `ResponseEntity<Page<DeadLetterEventDto>>` |
| `[POST]` | `[/api/admin/outbox/retry-failed]` | `AdminDashboardController.retryFailedOutbox` | `[{kind=header, name=X-Admin-Key, required=false, type=String}]` | `ResponseEntity<OutboxRetryResponse>` |
| `[GET]` | `[/api/admin/overview]` | `AdminDashboardController.getOverview` | `[{kind=header, name=X-Admin-Key, required=false, type=String}]` | `ResponseEntity<AdminOverviewResponse>` |
| `[GET]` | `[/api/audit/dlq]` | `AuditController.getDeadLetterEvents` | `[{kind=session, name=account_id, required=false, type=String}, {kind=query, name=null, required=true, defaultValue=0, type=int}, {kind=query, name=null, required=true, defaultValue=20, type=int}]` | `ResponseEntity<Page<DeadLetterEventDto>>` |
| `[GET]` | `[/api/audit/events]` | `AuditController.getAuditEvents` | `[{kind=session, name=account_id, required=false, type=String}, {kind=query, name=null, required=true, defaultValue=0, type=int}, {kind=query, name=null, required=true, defaultValue=20, type=int}]` | `ResponseEntity<Page<AuditLogDto>>` |
| `[GET]` | `[/api/fairness/seeds/active]` | `FairnessController.getActiveSeed` | `[{kind=session, name=account_id, required=false, type=String}]` | `ResponseEntity<SeedResponse>` |
| `[PUT]` | `[/api/fairness/seeds/client]` | `FairnessController.updateClientSeed` | `[{kind=session, name=account_id, required=false, type=String}, {kind=body, required=true, type=ClientSeedUpdateRequest}]` | `ResponseEntity<SeedResponse>` |
| `[POST]` | `[/api/fairness/seeds/rotate]` | `FairnessController.rotateSeed` | `[{kind=session, name=account_id, required=false, type=String}, {kind=body, required=false, type=SeedRotateRequest}]` | `ResponseEntity<SeedRotationResponse>` |
| `[GET]` | `[/api/fairness/verify]` | `FairnessController.verify` | `[{kind=query, name=null, required=true, defaultValue=DICE, type=GameType}, {kind=query, name=null, required=true, type=String}, {kind=query, name=null, required=true, type=String}, {kind=query, name=null, required=true, type=long}]` | `ResponseEntity<VerificationResponse>` |
| `[GET]` | `[/api/games/blackjack/history]` | `BlackjackController.getHistory` | `[{kind=session, name=account_id, required=false, type=String}, {kind=query, name=null, required=true, defaultValue=0, type=int}, {kind=query, name=null, required=true, defaultValue=20, type=int}]` | `ResponseEntity<Page<BlackjackRoundView>>` |
| `[GET]` | `[/api/games/blackjack/rounds/active]` | `BlackjackController.getActiveRound` | `[{kind=session, name=account_id, required=false, type=String}]` | `ResponseEntity<BlackjackRoundView>` |
| `[POST]` | `[/api/games/blackjack/rounds/{roundId}/actions]` | `BlackjackController.performAction` | `[{kind=path, name=null, type=UUID}, {kind=body, required=true, type=BlackjackActionRequest}, {kind=header, name=Idempotency-Key, required=true, type=String}, {kind=session, name=account_id, required=false, type=String}]` | `ResponseEntity<BlackjackRoundView>` |
| `[GET]` | `[/api/games/blackjack/rounds/{roundId}]` | `BlackjackController.getRound` | `[{kind=path, name=null, type=UUID}, {kind=session, name=account_id, required=false, type=String}]` | `ResponseEntity<BlackjackRoundView>` |
| `[POST]` | `[/api/games/blackjack/rounds]` | `BlackjackController.startRound` | `[{kind=body, required=true, type=StartBlackjackRequest}, {kind=header, name=Idempotency-Key, required=true, type=String}, {kind=session, name=account_id, required=false, type=String}]` | `ResponseEntity<BlackjackRoundView>` |
| `[POST]` | `[/api/games/dice/bet]` | `DiceController.playBet` | `[{kind=body, required=true, type=DiceBetRequest}, {kind=header, name=Idempotency-Key, required=true, type=String}, {kind=session, name=account_id, required=false, type=String}]` | `ResponseEntity<DiceBetResponse>` |
| `[GET]` | `[/api/games/dice/history]` | `DiceController.getHistory` | `[{kind=session, name=account_id, required=false, type=String}, {kind=query, name=null, required=true, defaultValue=0, type=int}, {kind=query, name=null, required=true, defaultValue=20, type=int}]` | `ResponseEntity<Page<DiceBetHistoryItem>>` |
| `[GET]` | `[/api/leaderboard]` | `LeaderboardController.getLeaderboard` | `[{kind=query, name=null, required=true, defaultValue=NET_PROFIT, type=LeaderboardMetric}, {kind=query, name=null, required=true, defaultValue=10, type=int}]` | `ResponseEntity<List<LeaderboardEntryDto>>` |
| `[GET]` | `[/api/metrics/prometheus]` | `MetricsController.prometheus` | `[]` | `ResponseEntity<String>` |
| `[POST]` | `[/api/sessions]` | `SessionController.createSession` | `[]` | `ResponseEntity<Map<String, String>>` |
| `[GET]` | `[/api/stats/me]` | `StatsController.getMyStats` | `[{kind=session, name=account_id, required=false, type=String}]` | `ResponseEntity<AccountStatsSummaryResponse>` |
| `[GET]` | `[/api/wallet/balance]` | `WalletController.getBalance` | `[{kind=session, name=account_id, required=false, type=String}]` | `ResponseEntity<BigDecimal>` |
| `[POST]` | `[/api/wallet/transactions]` | `WalletController.processTransaction` | `[{kind=body, required=true, type=TransactionRequest}, {kind=header, name=Idempotency-Key, required=false, type=String}, {kind=session, name=account_id, required=false, type=String}]` | `ResponseEntity<BigDecimal>` |

## 3. STOMP WebSocket Handlers (2)

| Destination (`/app/...`) | Handler | Parameters |
| :--- | :--- | :--- |
| `[/games/blackjack/action]` | `BlackjackController.handleStompAction` | `[{kind=stompPayload, required=true, type=StompBlackjackActionMessage}, {kind=stompHeader, name=Idempotency-Key, required=false, type=String}]` |
| `[/games/blackjack/start]` | `BlackjackController.handleStompStart` | `[{kind=stompPayload, required=true, type=StartBlackjackRequest}, {kind=stompHeader, name=Idempotency-Key, required=false, type=String}]` |

## 4. DTO & Enum Schemas

### `AccountStatsSummaryResponse` (record)
- `accountId`: `UUID`
- `totalBets`: `long`
- `totalWins`: `long`
- `totalWagered`: `BigDecimal`
- `totalPayout`: `BigDecimal`
- `netProfit`: `BigDecimal`
- `biggestPayout`: `BigDecimal`
- `byGame`: `List<PlayerStatsDto>`

### `AdminOverviewResponse` (record)
- `dbUp`: `boolean`
- `redisUp`: `boolean`
- `onlineAccounts`: `int`
- `activeWsConnections`: `int`
- `outboxPending`: `long`
- `outboxSent`: `long`
- `outboxFailed`: `long`
- `dlqCount`: `long`
- `totalAccounts`: `long`
- `totalHttpRequests`: `long`
- `totalRateLimitRejections`: `long`
- `timestamp`: `Instant`

### `AuditLogDto` (record)
- `id`: `UUID`
- `eventId`: `UUID`
- `eventType`: `String`
- `aggregateId`: `UUID`
- `gameType`: `GameType`
- `payloadJson`: `String`
- `occurredAt`: `Instant`
- `recordedAt`: `Instant`

### `BlackjackAction` (enum)
- Values: `[HIT, STAND, DOUBLE_DOWN, SPLIT, SURRENDER]`

### `BlackjackActionRequest` (record)
- `action`: `BlackjackAction`

### `BlackjackOutcome` (enum)
- Values: `[PLAYER_BLACKJACK, PLAYER_WIN, DEALER_WIN, PUSH, PLAYER_BUST, DEALER_BUST, SURRENDER]`

### `BlackjackRoundView` (record)
- `roundId`: `UUID`
- `state`: `BlackjackState`
- `outcome`: `BlackjackOutcome`
- `initialBet`: `BigDecimal`
- `totalBet`: `BigDecimal`
- `payout`: `BigDecimal`
- `doubled`: `boolean`
- `split`: `boolean`
- `splitDoubled`: `boolean`
- `activeHandIndex`: `int`
- `newBalance`: `BigDecimal`
- `playerCards`: `List<CardView>`
- `playerScore`: `int`
- `splitPlayerCards`: `List<CardView>`
- `splitPlayerScore`: `int`
- `dealerCards`: `List<CardView>`
- `dealerScore`: `int`
- `actions`: `List<BlackjackAction>`
- `canHit`: `boolean`
- `canStand`: `boolean`
- `canDoubleDown`: `boolean`
- `canSplit`: `boolean`
- `canSurrender`: `boolean`
- `serverSeedHash`: `String`
- `clientSeed`: `String`
- `nonce`: `long`
- `createdAt`: `Instant`
- `completedAt`: `Instant`

### `BlackjackState` (enum)
- Values: `[CREATED, BETTING, DEALING, PLAYER_TURN, DEALER_TURN, RESOLVING, COMPLETED]`

### `CardView` (record)
- `code`: `String`
- `rank`: `Rank`
- `suit`: `Suit`
- `hidden`: `boolean`

### `ClientSeedUpdateRequest` (record)
- `clientSeed`: `String`

### `DeadLetterEventDto` (record)
- `id`: `UUID`
- `originalQueue`: `String`
- `routingKey`: `String`
- `payload`: `String`
- `errorMessage`: `String`
- `receivedAt`: `Instant`

### `DiceBetHistoryItem` (record)
- `betId`: `UUID`
- `betAmount`: `BigDecimal`
- `target`: `BigDecimal`
- `condition`: `DiceCondition`
- `winChance`: `BigDecimal`
- `multiplier`: `BigDecimal`
- `rollResult`: `BigDecimal`
- `won`: `boolean`
- `payout`: `BigDecimal`
- `serverSeedHash`: `String`
- `clientSeed`: `String`
- `nonce`: `long`
- `createdAt`: `Instant`

### `DiceBetRequest` (record)
- `betAmount`: `BigDecimal`
- `target`: `BigDecimal`
- `condition`: `DiceCondition`

### `DiceBetResponse` (record)
- `betId`: `UUID`
- `betAmount`: `BigDecimal`
- `target`: `BigDecimal`
- `condition`: `DiceCondition`
- `winChance`: `BigDecimal`
- `multiplier`: `BigDecimal`
- `rollResult`: `BigDecimal`
- `won`: `boolean`
- `payout`: `BigDecimal`
- `newBalance`: `BigDecimal`
- `serverSeedHash`: `String`
- `clientSeed`: `String`
- `nonce`: `long`
- `createdAt`: `Instant`

### `DiceCondition` (enum)
- Values: `[UNDER, OVER]`

### `GameType` (enum)
- Values: `[DICE, BLACKJACK, ROULETTE, BACCARAT]`

### `LeaderboardEntryDto` (record)
- `rank`: `int`
- `accountId`: `UUID`
- `score`: `BigDecimal`

### `LeaderboardMetric` (enum)
- Values: `[NET_PROFIT, WAGERED]`

### `OutboxRetryResponse` (record)
- `requeued`: `int`
- `relayed`: `int`

### `PlayerStatsDto` (record)
- `gameType`: `GameType`
- `totalBets`: `long`
- `totalWins`: `long`
- `totalWagered`: `BigDecimal`
- `totalPayout`: `BigDecimal`
- `netProfit`: `BigDecimal`
- `biggestPayout`: `BigDecimal`
- `lastPlayedAt`: `Instant`

### `Rank` (enum)
- Values: `[TWO, THREE, FOUR, FIVE, SIX, SEVEN, EIGHT, NINE, TEN, JACK, QUEEN, KING, ACE]`

### `SeedResponse` (record)
- `seedId`: `UUID`
- `serverSeed`: `String`
- `serverSeedHash`: `String`
- `clientSeed`: `String`
- `nonce`: `long`
- `status`: `SeedStatus`
- `createdAt`: `Instant`
- `revealedAt`: `Instant`

### `SeedRotateRequest` (record)
- `nextClientSeed`: `String`

### `SeedRotationResponse` (record)
- `revealedSeed`: `SeedResponse`
- `activeSeed`: `SeedResponse`

### `SeedStatus` (enum)
- Values: `[ACTIVE, REVEALED]`

### `StartBlackjackRequest` (record)
- `betAmount`: `BigDecimal`

### `StompBlackjackActionMessage` (record)
- `roundId`: `UUID`
- `action`: `BlackjackAction`

### `Suit` (enum)
- Values: `[CLUBS, DIAMONDS, HEARTS, SPADES]`

### `TransactionRequest` (class)
- `amount`: `BigDecimal` [@NotNull, @Positive]
- `type`: `String`
- `idempotencyKey`: `String`

### `VerificationResponse` (record)
- `gameType`: `GameType`
- `serverSeedHash`: `String`
- `hmacHex`: `String`
- `rollResult`: `BigDecimal`
- `deck`: `List<String>`

