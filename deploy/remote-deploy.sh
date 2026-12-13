#!/usr/bin/env bash
# Runs on the VPS, in the deploy folder (next to compose.prod.yaml and .env). Called by CI over SSH:
#   remote-deploy.sh backend <tag>   or   remote-deploy.sh web <tag>
# Pins the service to <tag> in .env (so a later run or a reboot keeps it, and rolling back is
# running this with an older tag), pulls it, restarts only that service, waits for its healthcheck
# and then for the API through the web container.
set -euo pipefail

usage="usage: remote-deploy.sh backend|web <tag>"
service="${1:?$usage}"
tag="${2:?$usage}"
cd "$(dirname "$0")"

case "$service" in
  backend) var=LIJSTR_BACKEND_TAG ;;
  web) var=LIJSTR_WEB_TAG ;;
  *) echo "unknown service $service" >&2; exit 2 ;;
esac
[[ "$tag" =~ ^[A-Za-z0-9._-]+$ ]] || { echo "bad tag $tag" >&2; exit 2; }

# Both repos deploy here; one at a time.
if command -v flock >/dev/null; then
  exec 9>.deploy.lock
  flock 9
fi

previous="$(grep -E "^${var}=" .env | cut -d= -f2- || true)"
if grep -qE "^${var}=" .env; then
  sed -i.bak "s/^${var}=.*/${var}=${tag}/" .env && rm -f .env.bak
else
  echo "${var}=${tag}" >> .env
fi

compose=(docker compose -f compose.prod.yaml)
"${compose[@]}" pull "$service"
"${compose[@]}" up -d --no-deps "$service"

fail() {
  echo "$1; roll back with: $0 $service ${previous:-v3}" >&2
  "${compose[@]}" logs --tail 80 "$service" >&2
  exit 1
}

# The backend migrates on start (Flyway), so give it a few minutes.
healthy=""
for _ in $(seq 1 60); do
  status="$(docker inspect --format '{{.State.Health.Status}}' "$("${compose[@]}" ps -q "$service")" 2>/dev/null || echo starting)"
  if [[ "$status" == healthy ]]; then
    healthy=yes
    break
  fi
  sleep 5
done
[[ -n "$healthy" ]] || fail "$service $tag did not get healthy"

# The whole path: web's nginx to the backend.
for _ in $(seq 1 12); do
  if "${compose[@]}" exec -T web wget -qO /dev/null http://127.0.0.1/api/v1/ping; then
    echo "$service $tag is live (was ${previous:-unset})"
    exit 0
  fi
  sleep 5
done
fail "$service $tag is healthy, but /api/v1/ping through web fails"
