pipeline {
 agent any
 stages {
  stage('Inspect deployment environment') {
   steps { sh '''set +x
id
uname -a
command -v docker || true
docker compose version || true
docker ps --format '{{.Names}} {{.Image}} {{.Ports}}' || true
df -h /
free -m || true
ss -ltn || true
command -v java || true
command -v mvn || true
''' }
  }
 }
}
