ALTER TABLE organization ADD description varchar(1000), ADD enabled boolean NOT NULL DEFAULT true;
ALTER TABLE floor ADD enabled boolean NOT NULL DEFAULT true;
ALTER TABLE team ADD enabled boolean NOT NULL DEFAULT true;
ALTER TABLE ticket ADD resolved_at timestamptz, ADD organization_id bigint REFERENCES organization;
UPDATE ticket t SET organization_id=o.id FROM organization o
 WHERE t.status='APPROVED' AND t.code=o.code;
CREATE INDEX ix_ticket_owner ON ticket(requester_user_id, created_at DESC, id DESC);

-- V5 allowed duplicate unit numbers. Preserve them on upgrade. The API also
-- checks new numbers under the floor lock, including on legacy databases.
DO $$
BEGIN
 IF NOT EXISTS (SELECT 1 FROM team GROUP BY floor_id,unit_number HAVING count(*)>1) THEN
   CREATE UNIQUE INDEX uq_floor_unit ON team(floor_id,unit_number);
 ELSE
   CREATE INDEX ix_floor_unit ON team(floor_id,unit_number);
 END IF;
END $$;

CREATE VIEW enabled_floor AS
 SELECT f.* FROM floor f JOIN organization o ON o.id=f.organization_id
 WHERE f.enabled AND o.enabled;
CREATE VIEW enabled_team AS
 SELECT t.* FROM team t JOIN enabled_floor f ON f.id=t.floor_id WHERE t.enabled;
CREATE VIEW enabled_restroom AS
 SELECT r.* FROM restroom r JOIN enabled_floor f ON f.id=r.floor_id
 WHERE r.enabled AND (r.team_id IS NULL OR EXISTS (SELECT 1 FROM enabled_team t WHERE t.id=r.team_id));
