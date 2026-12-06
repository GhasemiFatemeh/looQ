create or replace view LOOQ_USERS as select id,first_name,last_name,username,email,role,enabled,created_at,updated_at from app_user;
create or replace view LOOQ_RESTROOMS as select id,name,restroom_type,status,version,created_at,updated_at from restroom;
create or replace view LOOQ_RESERVATIONS as select id,ticket_number,user_id,restroom_id,preference,status,queue_sequence,estimated_duration_minutes,created_at,ready_at,expires_at,started_at,estimated_end_at,completed_at,canceled_at,actual_duration_seconds,version from reservation;
create or replace view LOOQ_AUDIT as select id,actor_id,action,target_id,reason,created_at from admin_audit;
