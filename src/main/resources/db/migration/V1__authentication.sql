CREATE TABLE app_user (
 id VARCHAR2(36) PRIMARY KEY, first_name VARCHAR2(100) NOT NULL,
 last_name VARCHAR2(100) NOT NULL, username VARCHAR2(64) NOT NULL,
 password_hash VARCHAR2(100) NOT NULL, email VARCHAR2(254),
 role VARCHAR2(10) DEFAULT 'USER' NOT NULL CHECK (role IN ('USER','ADMIN')),
 enabled NUMBER(1) DEFAULT 1 NOT NULL CHECK (enabled IN (0,1)),
 token_version NUMBER DEFAULT 0 NOT NULL
);
CREATE UNIQUE INDEX uq_username_ci ON app_user (LOWER(TRIM(username)));
CREATE TABLE refresh_token (
 token_hash VARCHAR2(64) PRIMARY KEY, user_id VARCHAR2(36) NOT NULL REFERENCES app_user(id),
 expires_at TIMESTAMP WITH TIME ZONE NOT NULL, revoked NUMBER(1) DEFAULT 0 NOT NULL
);
CREATE INDEX ix_refresh_user ON refresh_token(user_id);
