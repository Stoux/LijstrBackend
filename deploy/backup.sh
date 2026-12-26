#!/bin/sh
# Nightly pg_dump for compose.prod.yaml's `backup` service: one custom-format dump a day in
# /backups (the host folder LIJSTR_BACKUP_DIR), older than LIJSTR_BACKUP_KEEP_DAYS deleted. Copying
# a running Postgres's data folder can give a backup that won't start; a dump always restores.
#
#   sh /backup.sh        wait for 03:30 every night, then dump
#   sh /backup.sh now    dump once, right away (before a risky step, or to test)
set -eu
umask 077

dump() {
  file="/backups/lijstr-$(date +%F-%H%M).dump"
  if pg_dump -Fc -f "$file.tmp"; then
    mv "$file.tmp" "$file"
    echo "backup: wrote $file ($(du -h "$file" | cut -f1))"
  else
    rm -f "$file.tmp"
    echo "backup: pg_dump failed" >&2
    return 1
  fi
  find /backups -name 'lijstr-*.dump' -mtime "+${KEEP_DAYS:-14}" -delete
}

if [ "${1:-}" = now ]; then
  dump
  exit
fi

while :; do
  now=$(date +%s)
  # 03:30 exists every night; 02:30 doesn't when the clocks go forward, and date fails on it
  next=$(date -d 'today 03:30' +%s)
  [ "$now" -lt "$next" ] || next=$(date -d 'tomorrow 03:30' +%s)
  sleep $((next - now))
  dump || true
done
