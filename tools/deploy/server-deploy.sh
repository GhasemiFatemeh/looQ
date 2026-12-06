set -eu
set +x
DEPLOY="$HOME/apps/restroom-queue"
mkdir -p "$DEPLOY"
chmod 700 "$DEPLOY"
cp app.jar "$DEPLOY/app.jar"
cp runtime.Dockerfile server-compose.yml "$DEPLOY/"
cd "$DEPLOY"
if [ ! -f .env ]; then
 umask 077
 printf 'ORACLE_ADMIN_PASSWORD=%s\nORACLE_PASSWORD=%s\nJWT_SECRET=%s\n' "$(openssl rand -hex 24)" "$(openssl rand -hex 24)" "$(openssl rand -base64 48 | tr -d '\n')" > .env
fi
if ! grep -q '^BOOTSTRAP_ADMIN_PASSWORD=' .env; then
 printf 'BOOTSTRAP_ADMIN_PASSWORD=%s\n' "$(openssl rand -hex 24)" >> .env
fi
docker inspect --format='{{.Config.Image}}' restroom-queue-api > previous-image.txt 2>/dev/null || true
printf '.env\nprevious-image.txt\n' > .dockerignore
export IMAGE_TAG="${JOB_BASE_NAME:-release}-$BUILD_NUMBER"
docker compose -p restroom-queue -f server-compose.yml config --quiet
rollback() {
 previous=$(cat previous-image.txt)
 if [ -n "$previous" ]; then
  docker tag "$previous" "restroom-queue-api:rollback-$BUILD_NUMBER"
  IMAGE_TAG="rollback-$BUILD_NUMBER" docker compose -p restroom-queue -f server-compose.yml up -d --no-build --no-deps api
 fi
}
trap 'rollback' EXIT
docker compose -p restroom-queue -f server-compose.yml up -d --build --wait --wait-timeout 900
for n in $(seq 1 60); do
 if curl -fsS http://192.168.16.106:8081/actuator/health > /dev/null; then
  echo 'Application OpenAPI endpoint is ready'
  trap - EXIT
  exit 0
 fi
 sleep 5
done
exit 1


