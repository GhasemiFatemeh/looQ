whenever sqlerror exit sql.sqlcode rollback
set echo off verify off feedback off serveroutput on
alter session set container=FREEPDB1;
declare
 n number;
 keeper varchar2(36);
 cursor rooms is select id from RESTROOM_QUEUE.restroom order by id for update;
begin
 for room in rooms loop null; end loop;
 lock table RESTROOM_QUEUE.app_user in exclusive mode;
 select count(*) into n from RESTROOM_QUEUE.app_user where lower(trim(username)) in ('hadis','fatemeh','queueadmin');
 if n <> 3 then raise_application_error(-20001,'All three retained accounts must exist; no changes made'); end if;
 select id into keeper from RESTROOM_QUEUE.app_user where lower(trim(username))='queueadmin';
 select count(*) into n from RESTROOM_QUEUE.reservation r join RESTROOM_QUEUE.app_user u on u.id=r.user_id where lower(trim(u.username)) not in ('hadis','fatemeh','queueadmin') and r.status in ('WAITING','READY','IN_USE');
 if n > 0 then raise_application_error(-20002,'Target accounts have active reservations; no accounts deleted'); end if;
 select count(*) into n from RESTROOM_QUEUE.app_user where lower(trim(username)) not in ('hadis','fatemeh','queueadmin');
 dbms_output.put_line('Accounts selected for deletion: '||n);
 -- Preserve audit history and explicitly retain original actor attribution.
 update RESTROOM_QUEUE.admin_audit a set reason=substr('[Deleted original actor '||a.actor_id||'] '||a.reason,1,500),actor_id=keeper where actor_id in (select id from RESTROOM_QUEUE.app_user where lower(trim(username)) not in ('hadis','fatemeh','queueadmin'));
 delete from RESTROOM_QUEUE.extension_request where reservation_id in (select r.id from RESTROOM_QUEUE.reservation r join RESTROOM_QUEUE.app_user u on u.id=r.user_id where lower(trim(u.username)) not in ('hadis','fatemeh','queueadmin'));
 delete from RESTROOM_QUEUE.reservation where user_id in (select id from RESTROOM_QUEUE.app_user where lower(trim(username)) not in ('hadis','fatemeh','queueadmin'));
 dbms_output.put_line('Related terminal reservations removed: '||sql%rowcount);
 delete from RESTROOM_QUEUE.refresh_token where user_id in (select id from RESTROOM_QUEUE.app_user where lower(trim(username)) not in ('hadis','fatemeh','queueadmin'));
 delete from RESTROOM_QUEUE.app_user where lower(trim(username)) not in ('hadis','fatemeh','queueadmin');
 dbms_output.put_line('Accounts deleted: '||sql%rowcount);
 commit;
end;
/
select username,role,enabled from RESTROOM_QUEUE.app_user order by username;
select count(*) as remaining_unwanted_users from RESTROOM_QUEUE.app_user where lower(trim(username)) not in ('hadis','fatemeh','queueadmin');
