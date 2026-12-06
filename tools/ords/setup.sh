set -eu
set +x
docker pull container-registry.oracle.com/database/ords:latest
docker image inspect --format='Entrypoint={{json .Config.Entrypoint}} Cmd={{json .Config.Cmd}}' container-registry.oracle.com/database/ords:latest
sh tools/ords/install.sh
