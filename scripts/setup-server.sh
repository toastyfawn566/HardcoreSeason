#!/usr/bin/env bash
# Rebuilds the plugin and the Paper server for the Minecraft version in gradle.properties.
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
cd "$root"

minecraft_version="$(grep '^minecraftVersion=' gradle.properties | cut -d= -f2 | tr -d '[:space:]')"
if [[ -z "$minecraft_version" ]]; then
  echo "minecraftVersion is missing from gradle.properties" >&2
  exit 1
fi

echo "Building HardcoreSeason for Minecraft $minecraft_version"
"$root/gradlew" --no-daemon build

server="$root/server"
mkdir -p "$server/plugins"

user_agent="hardcore-season/1.0 (local desktop setup)"
download="$(
  curl -fsSL -A "$user_agent" \
    "https://fill.papermc.io/v3/projects/paper/versions/${minecraft_version}/builds?channel=STABLE" \
    | python3 -c '
import json, sys
builds = json.load(sys.stdin)
if not builds:
    raise SystemExit("No stable Paper build for this Minecraft version")
download = builds[0]["downloads"]["server:default"]
print(builds[0]["id"])
print(download["checksums"]["sha256"])
print(download["url"])
'
)"
build_id="$(echo "$download" | sed -n '1p')"
checksum="$(echo "$download" | sed -n '2p')"
url="$(echo "$download" | sed -n '3p')"
jar="$server/paper-${minecraft_version}-${build_id}.jar"

if [[ ! -f "$jar" ]] || ! echo "$checksum  $jar" | sha256sum -c - >/dev/null 2>&1; then
  echo "Downloading Paper $minecraft_version build $build_id"
  curl -fL -A "$user_agent" -o "$jar.partial" "$url"
  echo "$checksum  $jar.partial" | sha256sum -c -
  mv "$jar.partial" "$jar"
fi
ln -sfn "$(basename "$jar")" "$server/paper.jar"

rm -f "$server/plugins"/HardcoreSeason*.jar
cp "$root/build/libs/HardcoreSeason.jar" "$server/plugins/HardcoreSeason.jar"

if [[ ! -f "$server/eula.txt" ]]; then
  printf 'eula=true\n' > "$server/eula.txt"
fi

if [[ ! -f "$server/server.properties" ]]; then
  cat > "$server/server.properties" <<'EOF'
level-name=lobby
difficulty=hard
hardcore=true
gamemode=survival
force-gamemode=false
online-mode=true
pvp=true
spawn-monsters=true
spawn-protection=0
max-players=10
view-distance=10
simulation-distance=8
motd=Hardcore Season
enable-command-block=false
white-list=false
enforce-whitelist=false
server-port=25565
EOF
fi

echo "Server is ready in $server"
echo "Start it with ./scripts/run.sh"
