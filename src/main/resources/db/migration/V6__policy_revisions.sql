ALTER TABLE users ADD COLUMN assignment_revision BIGINT NOT NULL DEFAULT 0 CHECK (assignment_revision >= 0);
ALTER TABLE plans ADD COLUMN policy_revision BIGINT NOT NULL DEFAULT 0 CHECK (policy_revision >= 0);
