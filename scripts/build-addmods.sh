#!/bin/sh
# Собирает мод «Add mods» (нужен JDK 21) и кладёт jar в assets лаунчера.
# Использование: JAVA21_HOME=/путь/к/jdk-21 ./scripts/build-addmods.sh
set -e
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
if [ -n "$JAVA21_HOME" ]; then export JAVA_HOME="$JAVA21_HOME"; fi
cd "$ROOT/UnrealAddMods"
chmod +x gradlew
./gradlew build --no-daemon
JAR="$(ls build/libs/unrealnoob-addmods-*.jar | grep -v -e sources -e dev | head -n1)"
[ -f "$JAR" ] || { echo "jar не найден в build/libs" >&2; exit 1; }
mkdir -p "$ROOT/FCL/src/main/assets/unrealnoob"
cp "$JAR" "$ROOT/FCL/src/main/assets/unrealnoob/unrealnoob-addmods.jar"
echo "Готово: FCL/src/main/assets/unrealnoob/unrealnoob-addmods.jar"
