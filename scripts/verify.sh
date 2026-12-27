#!/usr/bin/env bash
set -euo pipefail
checkout_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
if [[ "$(uname -s)" == "Darwin" ]]; then
  export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE="${TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE:-/var/run/docker.sock}"
  if [[ -z "${DOCKER_HOST:-}" ]]; then
    export DOCKER_HOST="$(docker context inspect --format '{{.Endpoints.docker.Host}}')"
  fi
fi
mvn -B -ntp -f "$checkout_root/../obs-tls/pom.xml" install -DskipTests
cmp "$checkout_root/api/src/main/proto/obs/acquiring/v1/acquiring.proto" "$checkout_root/../obs-acquiring-service/api/src/main/proto/obs/acquiring/v1/acquiring.proto"
mvn -B -ntp -f "$checkout_root/pom.xml" verify
