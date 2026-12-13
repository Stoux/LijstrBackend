#!/usr/bin/env bash
# Deploys Lijstr on the VPS: pulls both repos, builds both images here, restarts the stack and waits
# until it answers through the web container. Lives in the backend checkout; the frontend checkout
# sits next to it (LIJSTR_WEB_CONTEXT in deploy/.env). Needs only git and Docker.
#
#   deploy/deploy.sh             pull LIJSTR_BRANCH (default v3) in both repos, build, start
#   deploy/deploy.sh --no-pull   build and start what is checked out right now (rolling back)
#
# Everything runs from main, called on the script's last line: a `git pull` that changes this file
# mid-run can't trip bash, the new version is used next time.
set -euo pipefail

die() {
  echo "deploy: $*" >&2
  exit 1
}

# A value from deploy/.env, empty when unset.
env_value() {
  grep -E "^$1=" .env | tail -n 1 | cut -d= -f2- || true
}

update() {
  local dir="$1" branch="$2"
  if ! git -C "$dir" diff --quiet || ! git -C "$dir" diff --cached --quiet; then
    die "$dir has local changes"
  fi
  git -C "$dir" fetch --quiet origin "$branch"
  git -C "$dir" checkout --quiet "$branch"
  git -C "$dir" merge --quiet --ff-only "origin/$branch"
}

rev() {
  git -C "$1" rev-parse --short HEAD
}

wait_healthy() {
  local service="$1" id status
  # The backend migrates on start (Flyway), so give it a few minutes.
  for _ in $(seq 1 60); do
    id="$("${compose[@]}" ps -q "$service")"
    status="$(docker inspect --format '{{.State.Health.Status}}' "$id" 2>/dev/null || echo starting)"
    [[ "$status" == healthy ]] && return 0
    sleep 5
  done
  "${compose[@]}" logs --tail 80 "$service" >&2
  return 1
}

main() {
  local pull=yes
  [[ "${1:-}" == "--no-pull" ]] && pull=""

  local here backend web branch context
  here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
  backend="$(dirname "$here")"
  cd "$here"
  [[ -f .env ]] || die "no deploy/.env yet: copy .env.prod.example and fill it in (RUNBOOK.md)"
  branch="$(env_value LIJSTR_BRANCH)"
  context="$(env_value LIJSTR_WEB_CONTEXT)"
  web="$(cd "${context:-../../lijstr-frontend}" 2>/dev/null && pwd)" || die "no frontend checkout at ${context:-../../lijstr-frontend}"

  # One deploy at a time.
  if command -v flock >/dev/null; then
    exec 9>.deploy.lock
    flock -n 9 || die "another deploy is running"
  fi

  local was_backend was_web
  was_backend="$(rev "$backend")"
  was_web="$(rev "$web")"
  if [[ -n "$pull" ]]; then
    update "$backend" "${branch:-v3}"
    update "$web" "${branch:-v3}"
  fi
  local now_backend now_web
  now_backend="$(rev "$backend")"
  now_web="$(rev "$web")"
  echo "deploy: backend $was_backend -> $now_backend, web $was_web -> $now_web"
  printf 'SENTRY_RELEASE=%s\n' "$now_backend" > release.env

  compose=(docker compose -f compose.prod.yaml)
  "${compose[@]}" build --pull
  "${compose[@]}" up -d --remove-orphans

  local rollback="git -C $backend checkout $was_backend && git -C $web checkout $was_web && $here/deploy.sh --no-pull"
  wait_healthy backend || die "backend didn't get healthy; roll back with: $rollback"
  wait_healthy web || die "web didn't get healthy; roll back with: $rollback"
  for _ in $(seq 1 12); do
    if "${compose[@]}" exec -T web wget -qO /dev/null http://127.0.0.1/api/v1/ping; then
      echo "deploy: live (backend $now_backend, web $now_web)"
      echo "deploy: to roll back: $rollback"
      echo "deploy: afterwards, back to the branch with: $here/deploy.sh"
      return 0
    fi
    sleep 5
  done
  die "healthy, but /api/v1/ping through web fails; roll back with: $rollback"
}

main "$@"; exit
