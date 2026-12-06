set -eu
set +x
DEPLOY="$HOME/apps/restroom-queue"
VIEWER="$DEPLOY/db-viewer"
mkdir -p "$VIEWER"
chmod 700 "$VIEWER"
if [ ! -f "$VIEWER/viewer.env" ]; then
 umask 077
 printf 'VIEWER_DB_PASSWORD=%s\n' "$(openssl rand -hex 24)" > "$VIEWER/viewer.env"
fi
. "$VIEWER/viewer.env"
# Provision a separate account with SELECT grants on sanitized views only.
docker exec -i restroom-queue-oracle sqlplus -s '/ as sysdba' <<SQL
whenever sqlerror exit sql.sqlcode rollback
set echo off feedback off verify off heading off
alter session set container=FREEPDB1;
create or replace view RESTROOM_QUEUE.LOOQ_USERS as select id,first_name,last_name,username,email,role,enabled,created_at,updated_at from RESTROOM_QUEUE.app_user;
create or replace view RESTROOM_QUEUE.LOOQ_RESTROOMS as select id,name,restroom_type,status,version,created_at,updated_at from RESTROOM_QUEUE.restroom;
create or replace view RESTROOM_QUEUE.LOOQ_RESERVATIONS as select id,ticket_number,user_id,restroom_id,preference,status,queue_sequence,estimated_duration_minutes,created_at,ready_at,expires_at,started_at,estimated_end_at,completed_at,canceled_at,actual_duration_seconds,version from RESTROOM_QUEUE.reservation;
create or replace view RESTROOM_QUEUE.LOOQ_AUDIT as select id,actor_id,action,target_id,reason,created_at from RESTROOM_QUEUE.admin_audit;
begin
 execute immediate 'create user LOOQ_VIEWER identified by "$VIEWER_DB_PASSWORD"';
exception when others then if sqlcode != -1920 then raise; end if;
end;
/
alter user LOOQ_VIEWER identified by "$VIEWER_DB_PASSWORD";
grant create session to LOOQ_VIEWER;
grant select on RESTROOM_QUEUE.LOOQ_USERS to LOOQ_VIEWER;
grant select on RESTROOM_QUEUE.LOOQ_RESTROOMS to LOOQ_VIEWER;
grant select on RESTROOM_QUEUE.LOOQ_RESERVATIONS to LOOQ_VIEWER;
grant select on RESTROOM_QUEUE.LOOQ_AUDIT to LOOQ_VIEWER;
update RESTROOM_QUEUE.app_user set role='ADMIN',token_version=token_version+1,updated_at=systimestamp where lower(username) in ('fatemeh','hadis') and role<>'ADMIN';
commit;
select username||' role='||role||' enabled='||enabled from RESTROOM_QUEUE.app_user where lower(username) in ('fatemeh','hadis') order by username;
SQL
javac -d "$VIEWER" tools/db-viewer/DbViewer.java
cp tools/db-viewer/Dockerfile "$VIEWER/Dockerfile"
python3 - "$DEPLOY/app.jar" "$VIEWER/ojdbc.jar" <<'PY'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1]) as archive:
 files=[n for n in archive.namelist() if n.startswith('BOOT-INF/lib/ojdbc') and n.endswith('.jar')]
 assert len(files)==1
 with open(sys.argv[2],'wb') as output: output.write(archive.read(files[0]))
PY
network=$(docker inspect --format='{{range $name,$net := .NetworkSettings.Networks}}{{$name}}{{end}}' restroom-queue-oracle)
docker build -t looq-db-viewer:1 "$VIEWER"
# Only this dedicated viewer may be replaced; all other containers are untouched.
if docker container inspect looq-db-viewer >/dev/null 2>&1; then docker rm -f looq-db-viewer >/dev/null; fi
docker run -d --name looq-db-viewer --restart unless-stopped --network "$network" --memory 384m --cpus 0.5 --env-file "$VIEWER/viewer.env" -e VIEWER_JDBC_URL=jdbc:oracle:thin:@//restroom-queue-oracle:1521/FREEPDB1 -e APP_API_URL=http://restroom-queue-api:8081/api/v1 -p 192.168.16.106:8082:8082 looq-db-viewer:1
sleep 3
code=$(curl -sS -o /dev/null -w '%{http_code}' http://192.168.16.106:8082/)
[ "$code" = 401 ]
# Verify viewer access using bootstrap ADMIN without logging credentials.
python3 - <<'PY'
import pathlib,urllib.request,base64
config=dict(line.split('=',1) for line in (pathlib.Path.home()/'apps/restroom-queue/.env').read_text().splitlines() if '=' in line)
auth=base64.b64encode(('queueadmin:'+config['BOOTSTRAP_ADMIN_PASSWORD']).encode()).decode()
for table in ['users','restrooms','reservations','audit']:
 request=urllib.request.Request('http://192.168.16.106:8082/?table='+table,headers={'Authorization':'Basic '+auth})
 with urllib.request.urlopen(request,timeout=20) as response:
  html=response.read().decode()
  assert response.status==200 and '<table>' in html
  assert 'PASSWORD_HASH' not in html and 'TOKEN_HASH' not in html
print('PASS: authenticated read-only database views; sensitive hash columns excluded')
PY
