ALTER TABLE app_user ADD mobile_number VARCHAR2(11);
ALTER TABLE app_user ADD CONSTRAINT ck_mobile_number CHECK (mobile_number IS NULL OR REGEXP_LIKE(mobile_number, '^09[0-9]{9}$'));
CREATE TABLE sms_outbox (
 id VARCHAR2(80) PRIMARY KEY,
 reservation_id VARCHAR2(36) NOT NULL REFERENCES reservation(id) ON DELETE CASCADE,
 ready_version NUMBER(19) NOT NULL,
 mobile_number VARCHAR2(11),
 message_text VARCHAR2(1000 CHAR) NOT NULL,
 status VARCHAR2(20) NOT NULL CHECK(status IN ('PENDING','SENDING','ACCEPTED','FAILED','UNKNOWN','EXPIRED','SKIPPED')),
 created_at TIMESTAMP WITH TIME ZONE DEFAULT SYSTIMESTAMP NOT NULL,
 updated_at TIMESTAMP WITH TIME ZONE DEFAULT SYSTIMESTAMP NOT NULL,
 CONSTRAINT uq_sms_ready UNIQUE(reservation_id,ready_version)
);
CREATE INDEX ix_sms_status ON sms_outbox(status,created_at);
