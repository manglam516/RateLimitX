CREATE TABLE request_logs (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id BIGINT REFERENCES users(id),
    route_id BIGINT REFERENCES routes(id),
    method TEXT NOT NULL CHECK (method IN ('GET','POST','PUT','PATCH','DELETE','HEAD','OPTIONS','OTHER')),
    status_code SMALLINT NOT NULL CHECK (status_code BETWEEN 100 AND 599),
    latency_ms NUMERIC(12,3) NOT NULL CHECK (latency_ms >= 0 AND latency_ms <> 'NaN'),
    outcome TEXT NOT NULL CHECK (outcome IN ('SUCCESS','UPSTREAM_ERROR','CONNECTION_FAILURE','TIMEOUT',
        'RATE_LIMITED','AUTH_FAILURE','ROUTE_MISS','LIMITER_UNAVAILABLE','INVALID_REQUEST','GATEWAY_ERROR')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX request_logs_created_idx ON request_logs (created_at);
CREATE INDEX request_logs_owner_created_idx ON request_logs (user_id, created_at);
