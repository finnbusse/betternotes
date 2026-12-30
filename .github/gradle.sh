#!/usr/bin/env bash
# Runs Gradle and tries again when a library could not be fetched: several machines that ask at
# once are now and then refused by Maven Central (429). Any other failure counts at once.
set -o pipefail
log=$(mktemp)
for wait in 20 45 90 0; do
  ./gradlew "$@" 2>&1 | tee "$log" && exit 0
  grep -qE "Could not (GET|HEAD|download|resolve all files)|Received status code (429|5..)" "$log" || exit 1
  sleep "$wait"
done
exit 1
