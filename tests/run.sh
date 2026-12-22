#!/bin/sh
# Uses the dev API/libraries and generated dungeon data read-only. Each test run owns its overrides.
set -eu
cd "$(dirname "$0")/.."
S=${COLDMC_SERVER:-../../../../core/server}
J=${JAVA21_BIN:-/usr/local/opt/openjdk@21/bin}
T=build/tests
mkdir -p "$T"
CP="Prison.jar:$S/plugins/Vault.jar:$S/plugins/FastAsyncWorldEdit.jar:$S/plugins/worldguard.jar:$S/plugins/nexo-1.28.jar:$S/plugins/MythicMobs-5.11.2.jar:$S/plugins/MMOCore-1.13.1 -54.jar:$S/plugins/MythicLib-dist-1.7.1 90.jar:$(find "$S/libraries" -name '*.jar' | sort -r | paste -sd: -)"
"$J/javac" -proc:none -d "$T" -cp "$CP" tests/PrisonCheck.java
"$J/java" -ea -cp "$CP:$T" se.coldmc.prison.PrisonCheck "$S/plugins/Prison" "$T"
