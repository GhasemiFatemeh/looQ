CREATE SEQUENCE ticket_seq START WITH 1 INCREMENT BY 1 NOCACHE;
CREATE SEQUENCE queue_seq START WITH 1 INCREMENT BY 1 NOCACHE;
CREATE TABLE restroom (
 id NUMBER(19) PRIMARY KEY, name VARCHAR2(100) NOT NULL,
 restroom_type VARCHAR2(10) NOT NULL UNIQUE CHECK(restroom_type IN ('IRANIAN','WESTERN')),
 status VARCHAR2(20) DEFAULT 'AVAILABLE' NOT NULL CHECK(status IN ('AVAILABLE','RESERVED','OCCUPIED','CLEANING','OUT_OF_SERVICE')),
 version NUMBER(19) DEFAULT 0 NOT NULL, created_at TIMESTAMP WITH TIME ZONE DEFAULT SYSTIMESTAMP NOT NULL,
 updated_at TIMESTAMP WITH TIME ZONE DEFAULT SYSTIMESTAMP NOT NULL
);
INSERT INTO restroom(id,name,restroom_type) VALUES(1,'Iranian restroom','IRANIAN');
INSERT INTO restroom(id,name,restroom_type) VALUES(2,'Western restroom','WESTERN');
CREATE TABLE reservation (
 id VARCHAR2(36) PRIMARY KEY, ticket_number VARCHAR2(40) NOT NULL UNIQUE,
 user_id VARCHAR2(36) NOT NULL REFERENCES app_user(id), restroom_id NUMBER(19) REFERENCES restroom(id),
 preference VARCHAR2(10) NOT NULL CHECK(preference IN ('IRANIAN','WESTERN','ANY')),
 status VARCHAR2(20) NOT NULL CHECK(status IN ('WAITING','READY','IN_USE','COMPLETED','CANCELED','EXPIRED')),
 queue_sequence NUMBER(19) NOT NULL, estimated_duration_minutes NUMBER(5) NOT NULL CHECK(estimated_duration_minutes>0),
 created_at TIMESTAMP WITH TIME ZONE NOT NULL, ready_at TIMESTAMP WITH TIME ZONE,
 expires_at TIMESTAMP WITH TIME ZONE, started_at TIMESTAMP WITH TIME ZONE,
 estimated_end_at TIMESTAMP WITH TIME ZONE, completed_at TIMESTAMP WITH TIME ZONE,
 canceled_at TIMESTAMP WITH TIME ZONE, actual_duration_seconds NUMBER(19),
 overtime_notified NUMBER(1) DEFAULT 0 NOT NULL, reminder_notified NUMBER(1) DEFAULT 0 NOT NULL, version NUMBER(19) DEFAULT 0 NOT NULL,
 CONSTRAINT ck_assigned CHECK(status NOT IN ('READY','IN_USE') OR restroom_id IS NOT NULL),
 CONSTRAINT ck_started CHECK(status <> 'IN_USE' OR (started_at IS NOT NULL AND estimated_end_at IS NOT NULL))
);
CREATE UNIQUE INDEX ux_active_user ON reservation(CASE WHEN status IN ('WAITING','READY','IN_USE') THEN user_id ELSE NULL END);
CREATE UNIQUE INDEX ux_active_restroom ON reservation(CASE WHEN status IN ('READY','IN_USE') THEN restroom_id ELSE NULL END);
CREATE INDEX ix_queue ON reservation(status,queue_sequence);
CREATE INDEX ix_expiration ON reservation(status,expires_at);
CREATE INDEX ix_user_reservation ON reservation(user_id,created_at);
CREATE TABLE extension_request (
 reservation_id VARCHAR2(36) NOT NULL REFERENCES reservation(id), request_key VARCHAR2(128) NOT NULL,
 duration_minutes NUMBER(5) NOT NULL, estimated_end_at TIMESTAMP WITH TIME ZONE NOT NULL,
 PRIMARY KEY(reservation_id,request_key)
);
CREATE TABLE admin_audit (
 id VARCHAR2(36) PRIMARY KEY, actor_id VARCHAR2(36) NOT NULL REFERENCES app_user(id),
 action VARCHAR2(40) NOT NULL, target_id VARCHAR2(36) NOT NULL, reason VARCHAR2(500) NOT NULL,
 created_at TIMESTAMP WITH TIME ZONE NOT NULL
);
ALTER TABLE app_user ADD (created_at TIMESTAMP WITH TIME ZONE DEFAULT SYSTIMESTAMP NOT NULL, updated_at TIMESTAMP WITH TIME ZONE DEFAULT SYSTIMESTAMP NOT NULL);

