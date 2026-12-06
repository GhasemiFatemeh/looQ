set -eu
set +x
BASE="$HOME/apps/restroom-queue/ords"
mkdir -p "$BASE/package"
# Use Oracle's official distribution; no third-party ORDS build or database replacement.
if docker image inspect container-registry.oracle.com/database/ords:latest >/dev/null 2>&1; then
 export ORDS_IMAGE=container-registry.oracle.com/database/ords:latest
else
 if [ ! -f "$BASE/package/.complete" ]; then
  curl -fL --connect-timeout 10 --max-time 1200 --retry 2 -C - https://download.oracle.com/otn_software/java/ords/ords-latest.zip -o "$BASE/ords.zip"
  sha256sum "$BASE/ords.zip" > "$BASE/distribution.sha256"
  python3 - "$BASE" <<'PY'
import pathlib,sys,zipfile,shutil
base=pathlib.Path(sys.argv[1])
with zipfile.ZipFile(base/'ords.zip') as archive:
 archive.extractall(base/'unpacked')
entry=next((base/'unpacked').rglob('bin/ords'))
shutil.copytree(entry.parent.parent,base/'package',dirs_exist_ok=True)
(base/'package/.complete').touch()
PY
  chmod +x "$BASE/package/bin/ords"
 fi
 cp tools/ords/Dockerfile "$BASE/Dockerfile"
 docker build -t looq-ords-official:distribution "$BASE"
 export ORDS_IMAGE=looq-ords-official:distribution
fi
sh tools/ords/install.sh
