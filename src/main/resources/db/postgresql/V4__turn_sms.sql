ALTER TABLE app_user ADD mobile_number VARCHAR(11);
ALTER TABLE app_user ADD CONSTRAINT ck_mobile_number CHECK (mobile_number IS NULL OR mobile_number ~ '^09[0-9]{9}$');
CREATE TABLE sms_outbox (
 id VARCHAR(80) PRIMARY KEY,
 reservation_id VARCHAR(36) NOT NULL REFERENCES reservation(id) ON DELETE CASCADE,
 ready_version BIGINT NOT NULL,
 mobile_number VARCHAR(11),
 message_text VARCHAR(1000) NOT NULL,
 status VARCHAR(20) NOT NULL CHECK(status IN ('PENDING','SENDING','ACCEPTED','FAILED','UNKNOWN','EXPIRED','SKIPPED')),
 created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP NOT NULL,
 updated_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP NOT NULL,
 CONSTRAINT uq_sms_ready UNIQUE(reservation_id,ready_version)
);
CREATE INDEX ix_sms_status ON sms_outbox(status,created_at);
