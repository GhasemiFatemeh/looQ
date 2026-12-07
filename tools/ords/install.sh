set -eu
set +x
: "${ORDS_EDITOR_PASSWORD:?Jenkins database editor credential required}"
case "$ORDS_EDITOR_PASSWORD" in *[!A-Za-z0-9]*) echo 'Editor password requires SQL escaping; refusing unsafe interpolation'; exit 1;; esac
BASE="$HOME/apps/restroom-queue/ords"
mkdir -p "$BASE/config" "$BASE/www"
chmod 700 "$BASE" "$BASE/config"
. "$HOME/apps/restroom-queue/.env"
IMAGE=${ORDS_IMAGE:-container-registry.oracle.com/database/ords:latest}
network=$(docker inspect --format='{{range $name,$net := .NetworkSettings.Networks}}{{$name}}{{end}}' restroom-queue-oracle)
ORDS_BIN=$(docker run --rm --entrypoint /bin/sh "$IMAGE" -c 'command -v ords || find /opt /usr -type f -path "*/bin/ords" 2>/dev/null | head -n 1')
[ -n "$ORDS_BIN" ]
ords() { docker run --rm --user "$(id -u):$(id -g)" --network "$network" -v "$BASE/config:/config" --entrypoint "$ORDS_BIN" "$IMAGE" --config /config "$@"; }
if [ ! -f "$BASE/.installed" ]; then
 pool_password=$(openssl rand -hex 24)
 printf '%s\n%s\n' "$ORACLE_ADMIN_PASSWORD" "$pool_password" | docker run --rm -i --user "$(id -u):$(id -g)" --network "$network" -v "$BASE/config:/config" --entrypoint "$ORDS_BIN" "$IMAGE" --config /config install --admin-user SYS --proxy-user --db-hostname restroom-queue-oracle --db-port 1521 --db-servicename FREEPDB1 --feature-sdw true --gateway-mode disabled --log-folder /config/install-logs --password-stdin
 touch "$BASE/.installed"
fi
# Database Actions requires both Database API and REST-Enabled SQL.
ords config set database.api.enabled true
ords config set feature.sdw true
ords config set restEnabledSql.active true
ords config set security.verifySSL false
ords config set standalone.http.port 8080
ords config set standalone.doc.root /www
printf '%s\n' '<!doctype html><meta http-equiv="refresh" content="0;url=/ords/sql-developer"><a href="/ords/sql-developer">Oracle Database Actions</a>' > "$BASE/www/index.html"
docker exec -i restroom-queue-oracle sqlplus -s '/ as sysdba' <<SQL
whenever sqlerror exit sql.sqlcode rollback
set echo off verify off feedback off
alter session set container=FREEPDB1;
begin
 execute immediate 'create user FATEMEH identified by "$ORDS_EDITOR_PASSWORD"';
exception when others then if sqlcode != -1920 then raise; end if;
end;
/
alter user FATEMEH identified by "$ORDS_EDITOR_PASSWORD" account unlock;
grant create session to FATEMEH;
grant select,update on RESTROOM_QUEUE.LOOQ_USERS to FATEMEH;
grant select,update on RESTROOM_QUEUE.LOOQ_RESTROOMS to FATEMEH;
grant select,update on RESTROOM_QUEUE.LOOQ_RESERVATIONS to FATEMEH;
grant select on RESTROOM_QUEUE.LOOQ_AUDIT to FATEMEH;
create or replace view FATEMEH.USERS as select * from RESTROOM_QUEUE.LOOQ_USERS;
create or replace view FATEMEH.RESTROOMS as select * from RESTROOM_QUEUE.LOOQ_RESTROOMS;
create or replace view FATEMEH.RESERVATIONS as select * from RESTROOM_QUEUE.LOOQ_RESERVATIONS;
create or replace view FATEMEH.AUDIT_HISTORY as select * from RESTROOM_QUEUE.LOOQ_AUDIT;
begin
 ords_admin.enable_schema(p_enabled=>true,p_schema=>'FATEMEH',p_url_mapping_type=>'BASE_PATH',p_url_mapping_pattern=>'fatemeh',p_auto_rest_auth=>true);
 commit;
end;
/
SQL
run_ords() {
 docker run -d --name "$1" --restart unless-stopped --user "$(id -u):$(id -g)" --memory 1g --cpus 1 --network "$network" -e JAVA_TOOL_OPTIONS=-Xmx512m -v "$BASE/config:/config" -v "$BASE/www:/www:ro" -p "$2:8080" --entrypoint "$ORDS_BIN" "$IMAGE" --config /config serve
}
if docker container inspect looq-ords-check >/dev/null 2>&1; then docker rm -f looq-ords-check >/dev/null; fi
run_ords looq-ords-check 127.0.0.1:18082
ready=false
for attempt in $(seq 1 60); do
 if curl -fsS http://127.0.0.1:18082/ords/sql-developer > /dev/null; then ready=true; break; fi
 sleep 3
done
[ "$ready" = true ]
ORDS_TEST_URL=http://127.0.0.1:18082 python3 tools/ords/verify.py
# Switch only after authenticated read/write-capability tests succeed.
rollback() { docker stop looq-ords >/dev/null 2>&1 || true; docker start looq-db-viewer >/dev/null; }
trap rollback EXIT
docker stop looq-db-viewer >/dev/null
if docker container inspect looq-ords >/dev/null 2>&1; then docker rm -f looq-ords >/dev/null; fi
run_ords looq-ords 192.168.16.106:8082
ready=false
for attempt in $(seq 1 60); do
 if curl -fsS http://192.168.16.106:8082/ords/sql-developer > /dev/null; then ready=true; break; fi
 sleep 3
done
if [ "$ready" != true ]; then docker stop looq-ords >/dev/null; docker start looq-db-viewer >/dev/null; exit 1; fi
ORDS_TEST_URL=http://192.168.16.106:8082 python3 tools/ords/verify.py
docker rm -f looq-ords-check >/dev/null
curl -fsS http://192.168.16.106:8081/actuator/health
trap - EXIT
echo 'PASS: Oracle Database Actions available on 8082; old viewer retained stopped for rollback'

