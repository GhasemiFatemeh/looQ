set -eu
set +x
docker pull container-registry.oracle.com/database/ords:latest
docker image inspect --format='Entrypoint={{json .Config.Entrypoint}} Cmd={{json .Config.Cmd}}' container-registry.oracle.com/database/ords:latest
docker run --rm --entrypoint /bin/sh container-registry.oracle.com/database/ords:latest -c 'command -v ords; ords --version; ords install --help'

sh tools/ords/install.sh
