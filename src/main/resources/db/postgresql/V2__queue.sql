CREATE SEQUENCE ticket_seq START WITH 1 INCREMENT BY 1 CACHE 1;
CREATE SEQUENCE queue_seq START WITH 1 INCREMENT BY 1 CACHE 1;
CREATE TABLE restroom (
 id BIGINT PRIMARY KEY, name VARCHAR(100) NOT NULL,
 restroom_type VARCHAR(10) NOT NULL UNIQUE CHECK(restroom_type IN ('IRANIAN','WESTERN')),
 status VARCHAR(20) DEFAULT 'AVAILABLE' NOT NULL CHECK(status IN ('AVAILABLE','RESERVED','OCCUPIED','CLEANING','OUT_OF_SERVICE')),
 version BIGINT DEFAULT 0 NOT NULL, created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP NOT NULL,
 updated_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP NOT NULL
);
INSERT INTO restroom(id,name,restroom_type) VALUES(1,'Iranian restroom','IRANIAN');
INSERT INTO restroom(id,name,restroom_type) VALUES(2,'Western restroom','WESTERN');
CREATE TABLE reservation (
 id VARCHAR(36) PRIMARY KEY, ticket_number VARCHAR(40) NOT NULL UNIQUE,
 user_id VARCHAR(36) NOT NULL REFERENCES app_user(id), restroom_id BIGINT REFERENCES restroom(id),
 preference VARCHAR(10) NOT NULL CHECK(preference IN ('IRANIAN','WESTERN','ANY')),
 status VARCHAR(20) NOT NULL CHECK(status IN ('WAITING','READY','IN_USE','COMPLETED','CANCELED','EXPIRED')),
 queue_sequence BIGINT NOT NULL, estimated_duration_minutes INTEGER NOT NULL CHECK(estimated_duration_minutes>0),
 created_at TIMESTAMP WITH TIME ZONE NOT NULL, ready_at TIMESTAMP WITH TIME ZONE,
 expires_at TIMESTAMP WITH TIME ZONE, started_at TIMESTAMP WITH TIME ZONE,
 estimated_end_at TIMESTAMP WITH TIME ZONE, completed_at TIMESTAMP WITH TIME ZONE,
 canceled_at TIMESTAMP WITH TIME ZONE, actual_duration_seconds BIGINT,
 overtime_notified INTEGER DEFAULT 0 NOT NULL, reminder_notified INTEGER DEFAULT 0 NOT NULL, version BIGINT DEFAULT 0 NOT NULL,
 CONSTRAINT ck_assigned CHECK(status NOT IN ('READY','IN_USE') OR restroom_id IS NOT NULL),
 CONSTRAINT ck_started CHECK(status <> 'IN_USE' OR (started_at IS NOT NULL AND estimated_end_at IS NOT NULL))
);
CREATE UNIQUE INDEX ux_active_user ON reservation((CASE WHEN status IN ('WAITING','READY','IN_USE') THEN user_id ELSE NULL END));
CREATE UNIQUE INDEX ux_active_restroom ON reservation((CASE WHEN status IN ('READY','IN_USE') THEN restroom_id ELSE NULL END));
CREATE INDEX ix_queue ON reservation(status,queue_sequence);
CREATE INDEX ix_expiration ON reservation(status,expires_at);
CREATE INDEX ix_user_reservation ON reservation(user_id,created_at);
CREATE TABLE extension_request (
 reservation_id VARCHAR(36) NOT NULL REFERENCES reservation(id), request_key VARCHAR(128) NOT NULL,
 duration_minutes INTEGER NOT NULL, estimated_end_at TIMESTAMP WITH TIME ZONE NOT NULL,
 PRIMARY KEY(reservation_id,request_key)
);
CREATE TABLE admin_audit (
 id VARCHAR(36) PRIMARY KEY, actor_id VARCHAR(36) NOT NULL REFERENCES app_user(id),
 action VARCHAR(40) NOT NULL, target_id VARCHAR(36) NOT NULL, reason VARCHAR(500) NOT NULL,
 created_at TIMESTAMP WITH TIME ZONE NOT NULL
);
ALTER TABLE app_user ADD created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP NOT NULL, ADD updated_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP NOT NULL;

