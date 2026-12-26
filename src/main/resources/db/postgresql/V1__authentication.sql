CREATE TABLE app_user (
 id VARCHAR(36) PRIMARY KEY, first_name VARCHAR(100) NOT NULL,
 last_name VARCHAR(100) NOT NULL, username VARCHAR(64) NOT NULL,
 password_hash VARCHAR(100) NOT NULL, email VARCHAR(254),
 role VARCHAR(10) DEFAULT 'USER' NOT NULL CHECK (role IN ('USER','ADMIN')),
 enabled INTEGER DEFAULT 1 NOT NULL CHECK (enabled IN (0,1)),
 token_version INTEGER DEFAULT 0 NOT NULL
);
CREATE UNIQUE INDEX uq_username_ci ON app_user (LOWER(TRIM(username)));
CREATE TABLE refresh_token (
 token_hash VARCHAR(64) PRIMARY KEY, user_id VARCHAR(36) NOT NULL REFERENCES app_user(id),
 expires_at TIMESTAMP WITH TIME ZONE NOT NULL, revoked INTEGER DEFAULT 0 NOT NULL
);
CREATE INDEX ix_refresh_user ON refresh_token(user_id);
