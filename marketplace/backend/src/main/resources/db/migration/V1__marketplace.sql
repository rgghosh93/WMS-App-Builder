-- The people in R&D who use the marketplace. Passwords are kept as salted PBKDF2 hashes.
CREATE TABLE admins (
    id              UUID PRIMARY KEY,
    user_id         VARCHAR(40)  NOT NULL,
    name            VARCHAR(100) NOT NULL,
    password_hash   VARCHAR(200) NOT NULL,
    failed_attempts INT          NOT NULL DEFAULT 0,
    locked_until    TIMESTAMP WITH TIME ZONE,
    created_at      TIMESTAMP WITH TIME ZONE NOT NULL,
    created_by      VARCHAR(40),
    CONSTRAINT uq_admins_user_id UNIQUE (user_id)
);

-- Who is signed in. Only a hash of each session's token is kept.
CREATE TABLE admin_sessions (
    token_hash VARCHAR(64) PRIMARY KEY,
    admin_id   UUID NOT NULL REFERENCES admins (id) ON DELETE CASCADE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL
);

-- The customers' WMS environments the marketplace reads, each with the key it was given to read it.
CREATE TABLE environments (
    id             UUID PRIMARY KEY,
    customer       VARCHAR(100) NOT NULL,
    name           VARCHAR(100) NOT NULL,
    url            VARCHAR(300) NOT NULL,
    feed_key       VARCHAR(200) NOT NULL,
    builder        BOOLEAN,
    last_synced_at TIMESTAMP WITH TIME ZONE,
    last_problem   VARCHAR(500),
    created_at     TIMESTAMP WITH TIME ZONE NOT NULL,
    created_by     VARCHAR(40)  NOT NULL,
    CONSTRAINT uq_environments_name UNIQUE (customer, name)
);

-- Each environment's change requests, as they were when it was last read.
CREATE TABLE change_requests (
    id              UUID PRIMARY KEY,
    environment_id  UUID         NOT NULL REFERENCES environments (id) ON DELETE CASCADE,
    remote_id       UUID         NOT NULL,
    number          VARCHAR(20)  NOT NULL,
    title           VARCHAR(200) NOT NULL,
    status          VARCHAR(20)  NOT NULL,
    requested_by    VARCHAR(40),
    created_at      TIMESTAMP WITH TIME ZONE,
    updated_at      TIMESTAMP WITH TIME ZONE,
    accepted_at     TIMESTAMP WITH TIME ZONE,
    accepted_by     VARCHAR(40),
    summary_state   VARCHAR(20),
    summary         TEXT,
    summary_by      VARCHAR(40),
    summary_at      TIMESTAMP WITH TIME ZONE,
    summary_problem VARCHAR(500),
    CONSTRAINT uq_change_requests_remote UNIQUE (environment_id, remote_id)
);
CREATE INDEX ix_change_requests_environment ON change_requests (environment_id);
