-- CasinoCore baseline schema matching all 10 JPA entities

CREATE TABLE IF NOT EXISTS accounts (
    id UUID NOT NULL PRIMARY KEY,
    created_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE IF NOT EXISTS wallet_transactions (
    id UUID NOT NULL PRIMARY KEY,
    account_id UUID NOT NULL REFERENCES accounts(id),
    amount NUMERIC(19, 4) NOT NULL,
    transaction_type VARCHAR(255) NOT NULL,
    idempotency_key VARCHAR(255),
    game_type VARCHAR(32),
    round_id UUID,
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_wallet_tx_account_idempotency UNIQUE (account_id, idempotency_key)
);

CREATE TABLE IF NOT EXISTS game_seeds (
    id UUID NOT NULL PRIMARY KEY,
    account_id UUID NOT NULL REFERENCES accounts(id),
    server_seed VARCHAR(64) NOT NULL,
    server_seed_hash VARCHAR(64) NOT NULL,
    client_seed VARCHAR(64) NOT NULL,
    nonce BIGINT NOT NULL DEFAULT 0,
    status VARCHAR(16) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    revealed_at TIMESTAMPTZ
);

CREATE INDEX IF NOT EXISTS idx_game_seeds_account_created
    ON game_seeds (account_id, created_at);

CREATE TABLE IF NOT EXISTS dice_bets (
    id UUID NOT NULL PRIMARY KEY,
    account_id UUID NOT NULL REFERENCES accounts(id),
    seed_id UUID NOT NULL REFERENCES game_seeds(id),
    bet_amount NUMERIC(19, 4) NOT NULL,
    target NUMERIC(5, 2) NOT NULL,
    condition VARCHAR(10) NOT NULL,
    win_chance NUMERIC(5, 2) NOT NULL,
    multiplier NUMERIC(10, 4) NOT NULL,
    roll_result NUMERIC(5, 2) NOT NULL,
    payout NUMERIC(19, 4) NOT NULL,
    won BOOLEAN NOT NULL,
    server_seed_hash VARCHAR(64) NOT NULL,
    client_seed VARCHAR(64) NOT NULL,
    nonce BIGINT NOT NULL,
    idempotency_key VARCHAR(128),
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_dice_bets_seed_nonce UNIQUE (seed_id, nonce),
    CONSTRAINT uq_dice_bets_account_idempotency UNIQUE (account_id, idempotency_key)
);

CREATE INDEX IF NOT EXISTS idx_dice_bets_account_created
    ON dice_bets (account_id, created_at);

CREATE TABLE IF NOT EXISTS blackjack_rounds (
    id UUID NOT NULL PRIMARY KEY,
    account_id UUID NOT NULL REFERENCES accounts(id),
    seed_id UUID NOT NULL REFERENCES game_seeds(id),
    initial_bet NUMERIC(19, 4) NOT NULL,
    total_bet NUMERIC(19, 4) NOT NULL,
    payout NUMERIC(19, 4) NOT NULL,
    doubled BOOLEAN NOT NULL DEFAULT FALSE,
    state VARCHAR(24) NOT NULL,
    outcome VARCHAR(24),
    deck_cards VARCHAR(256) NOT NULL,
    next_draw_index INTEGER NOT NULL,
    player_cards VARCHAR(256) NOT NULL,
    dealer_cards VARCHAR(256) NOT NULL,
    action_history VARCHAR(512) NOT NULL DEFAULT '',
    action_count INTEGER NOT NULL DEFAULT 0,
    server_seed_hash VARCHAR(64) NOT NULL,
    client_seed VARCHAR(64) NOT NULL,
    nonce BIGINT NOT NULL,
    idempotency_key VARCHAR(128),
    last_action_idempotency_key VARCHAR(128),
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    completed_at TIMESTAMPTZ,
    CONSTRAINT uq_blackjack_rounds_seed_nonce UNIQUE (seed_id, nonce),
    CONSTRAINT uq_blackjack_rounds_account_idempotency UNIQUE (account_id, idempotency_key)
);

CREATE INDEX IF NOT EXISTS idx_blackjack_rounds_account_state
    ON blackjack_rounds (account_id, state);

CREATE INDEX IF NOT EXISTS idx_blackjack_rounds_account_created
    ON blackjack_rounds (account_id, created_at);

CREATE TABLE IF NOT EXISTS outbox_events (
    id UUID NOT NULL PRIMARY KEY,
    event_id UUID NOT NULL UNIQUE,
    event_type VARCHAR(64) NOT NULL,
    aggregate_id UUID NOT NULL,
    routing_key VARCHAR(128) NOT NULL,
    payload_json TEXT NOT NULL,
    version INTEGER NOT NULL,
    status VARCHAR(16) NOT NULL,
    attempts INTEGER NOT NULL,
    next_attempt_at TIMESTAMPTZ NOT NULL,
    last_error VARCHAR(512),
    created_at TIMESTAMPTZ NOT NULL,
    published_at TIMESTAMPTZ
);

CREATE INDEX IF NOT EXISTS idx_outbox_events_status_next_attempt
    ON outbox_events (status, next_attempt_at, created_at);

CREATE TABLE IF NOT EXISTS processed_events (
    id UUID NOT NULL PRIMARY KEY,
    consumer_group VARCHAR(64) NOT NULL,
    event_id UUID NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    processed_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_processed_events_group_event UNIQUE (consumer_group, event_id)
);

CREATE TABLE IF NOT EXISTS audit_logs (
    id UUID NOT NULL PRIMARY KEY,
    event_id UUID NOT NULL UNIQUE,
    event_type VARCHAR(64) NOT NULL,
    aggregate_id UUID NOT NULL,
    account_id UUID NOT NULL,
    game_type VARCHAR(32) NOT NULL,
    payload_json TEXT NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL,
    recorded_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_audit_logs_account_occurred
    ON audit_logs (account_id, occurred_at);

CREATE TABLE IF NOT EXISTS player_stats (
    id UUID NOT NULL PRIMARY KEY,
    account_id UUID NOT NULL,
    game_type VARCHAR(32) NOT NULL,
    total_bets BIGINT NOT NULL,
    total_wins BIGINT NOT NULL,
    total_wagered NUMERIC(19, 4) NOT NULL,
    total_payout NUMERIC(19, 4) NOT NULL,
    net_profit NUMERIC(19, 4) NOT NULL,
    biggest_payout NUMERIC(19, 4) NOT NULL,
    last_played_at TIMESTAMPTZ NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uq_player_stats_account_game UNIQUE (account_id, game_type)
);

CREATE TABLE IF NOT EXISTS dead_letter_events (
    id UUID NOT NULL PRIMARY KEY,
    original_queue VARCHAR(128) NOT NULL,
    routing_key VARCHAR(128) NOT NULL,
    payload TEXT NOT NULL,
    error_message VARCHAR(1024),
    received_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_dead_letter_events_received
    ON dead_letter_events (received_at);
