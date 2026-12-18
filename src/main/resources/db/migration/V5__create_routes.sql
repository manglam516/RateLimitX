CREATE TABLE routes (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name VARCHAR(100) NOT NULL CHECK (btrim(name) <> ''),
    path_prefix VARCHAR(255) NOT NULL UNIQUE CHECK (path_prefix ~ '^/gateway(/[A-Za-z0-9_-]+)+$'),
    target_url VARCHAR(512) NOT NULL CHECK (btrim(target_url) <> ''),
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
