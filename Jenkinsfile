pipeline {
 agent any
 options { disableConcurrentBuilds(); skipDefaultCheckout(true); timestamps(); timeout(time:45,unit:'MINUTES') }
 parameters { booleanParam(name: 'SETUP_ORDS', defaultValue: false, description: 'Install official Oracle Database Actions panel'); booleanParam(name: 'PRUNE_OTHER_USERS', defaultValue: false, description: 'Explicit cleanup retaining three administrators; refuses active reservations'); booleanParam(name: 'SETUP_DB_VIEWER', defaultValue: false, description: 'Provision read-only viewer and the requested existing administrator roles'); booleanParam(name: 'OPERATIONS_ONLY', defaultValue: false, description: 'Run requested operations without rebuilding the app') }
 environment { TESTCONTAINERS_RYUK_DISABLED='true'; TESTCONTAINERS_CHECKS_DISABLE='true'; DOCKER_API_VERSION='1.44' }
 stages {
  stage('Checkout backend') { steps { checkout scm } }
  stage('Oracle Database Actions') { when { expression { params.SETUP_ORDS } }; steps { withCredentials([usernamePassword(credentialsId: 'looq-ords-editor', usernameVariable: 'ORDS_EDITOR_USER', passwordVariable: 'ORDS_EDITOR_PASSWORD')]) { sh 'sh tools/ords/setup.sh' } } }
  stage('Requested user cleanup') { when { expression { params.PRUNE_OTHER_USERS } }; steps { sh "docker exec -i restroom-queue-oracle sqlplus -s '/ as sysdba' < tools/operations/prune-users.sql" } }
  stage('Database viewer setup') { when { expression { params.SETUP_DB_VIEWER } }; steps { sh 'sh tools/db-viewer/setup.sh' } }
  stage('Checkout frontend') { when { expression { !params.OPERATIONS_ONLY } }; steps { dir('frontend') { git branch:'main',credentialsId:'looq-git',url:'http://192.168.16.102:3000/h.sarlak/LooQ.git' } } }
  stage('Frontend build') { when { expression { !params.OPERATIONS_ONLY } }; steps { sh 'sh tools/deploy/build-frontend.sh' } }
  stage('Backend unit tests') { when { expression { !params.OPERATIONS_ONLY } }; steps { sh 'mvn -B -s maven-settings.xml -Dtest=AuthServiceTest,QueueStateTest,CorsConfigTest,TurnSmsTest test'; sh 'mkdir -p target/unit-reports; cp target/surefire-reports/TEST-com.restroom.queue.AuthServiceTest.xml target/surefire-reports/TEST-com.restroom.queue.QueueStateTest.xml target/surefire-reports/TEST-com.restroom.queue.CorsConfigTest.xml target/surefire-reports/TEST-com.restroom.queue.TurnSmsTest.xml target/unit-reports/' } }
  stage('Oracle integration tests') { when { expression { !params.OPERATIONS_ONLY } }; environment { RUN_ORACLE_TESTS='true' }; steps { sh 'mvn -B -s maven-settings.xml -Dtest=QueueOracleTest test' } }
  stage('Package frontend and backend') { when { expression { !params.OPERATIONS_ONLY } }; steps { sh 'mvn -B -s maven-settings.xml -DskipTests package'; sh 'jar tf target/queue-1.0.0.jar | grep BOOT-INF/classes/static/index.html' } }
  stage('Deploy single application') { when { expression { !params.OPERATIONS_ONLY } }; steps { sh '''set -eu
cp target/queue-1.0.0.jar app.jar
cp tools/deploy/runtime.Dockerfile tools/deploy/server-compose.yml tools/deploy/server-deploy.sh .
sh server-deploy.sh
''' } }
  stage('Verify application') { when { expression { !params.OPERATIONS_ONLY } }; steps { sh '''set -eu
curl -fsS http://192.168.16.106:8081/actuator/health
curl -fsS http://192.168.16.106:8081/ | grep 'id="root"'
curl -fsS http://192.168.16.106:8081/panel/account | grep 'id="root"'
curl -fsS http://192.168.16.106:8081/v3/api-docs > /dev/null
python3 tools/deploy/check-admin-timeout.py
''' } }
 }
 post {
  always { script { if (!params.OPERATIONS_ONLY) { junit allowEmptyResults:true,testResults:'target/unit-reports/*.xml,target/surefire-reports/TEST-com.restroom.queue.QueueOracleTest.xml' } }; sh 'free -m; df -h /; docker stats --no-stream --format "table {{.Name}}\\t{{.CPUPerc}}\\t{{.MemUsage}}"' }
  success { script { if (!params.OPERATIONS_ONLY) { archiveArtifacts artifacts:'target/queue-1.0.0.jar',fingerprint:true } } }
 }
}








