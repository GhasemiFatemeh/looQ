set -eu
# Install only into this Jenkins workspace if the agent has no compatible Node.
if ! command -v node >/dev/null 2>&1 || ! command -v npm >/dev/null 2>&1 || ! node -e 'if(Number(process.versions.node.split(".")[0])<22)process.exit(1)'; then
 version=24.11.1
 archive="node-v$version-linux-x64.tar.xz"
 mkdir -p .build-tools
 cd .build-tools
 if [ ! -d "node-v$version-linux-x64" ]; then
  curl -fsS --retry 3 "https://nodejs.org/dist/v$version/$archive" -o "$archive"
  curl -fsS --retry 3 "https://nodejs.org/dist/v$version/SHASUMS256.txt" -o SHASUMS256.txt
  grep " $archive\$" SHASUMS256.txt | sha256sum -c -
  tar -xf "$archive"
 fi
 export PATH="$PWD/node-v$version-linux-x64/bin:$PATH"
 cd ..
fi
node --version
npm --version
cd frontend
npm ci --no-audit --no-fund
VITE_API_BASE_URL=/api/v1 VITE_USE_MOCK_API=false npm run build
cd ..
# Generated assets belong to the build output, not committed backend sources.
mkdir -p src/main/resources/static
cp -R frontend/dist/. src/main/resources/static/
