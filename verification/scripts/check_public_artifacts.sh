#!/usr/bin/env bash
set -euo pipefail
# Runs the public-artifact check through the Gradle verification task.
cd "$(dirname "$0")/../.."
exec ./gradlew :app:verifyPublicArtifacts "$@"
