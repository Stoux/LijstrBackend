# Lijstr v3 runbook

Production runs as its own compose project (`lijstr-v3`) on the VPS, next to the old site, behind
the existing jwilder **nginx-proxy** (+ acme-companion). Like the old site, GitHub only runs the
checks; the VPS pulls both repos and builds the images itself (`deploy/deploy.sh`). It needs
nothing but git and Docker. Three containers:

| Service | Built from | Networks | Notes |
|---|---|---|---|
| `web` | the frontend checkout | `app`, proxy network | nginx: the Angular build, `/api` to the backend, security headers, old-URL 301s |
| `backend` | the backend checkout | `app`, `data` | Spring on 8090, Actuator on 8091 (never published); Flyway migrates on start |
| `db` | `postgres:18` | `data` (internal, no way out) | volume `lijstr-v3_db-data` |

The backend image builds without a database or Docker socket: its build stage is Postgres 18 with
the JDK copied in, and runs a throwaway server for jOOQ codegen. Nothing publishes a port; only
nginx-proxy reaches `web`. Logs are json-file, 5 × 10 MB per container. Everything restarts
`unless-stopped`.

On the VPS the two checkouts sit next to each other, e.g. `/srv/lijstr/lijstr-backend` and
`/srv/lijstr/lijstr-frontend`. Commands below run in the backend's `deploy` folder, and `dc` is
short for `docker compose -f compose.prod.yaml`:

```sh
cd /srv/lijstr/lijstr-backend/deploy && alias dc='docker compose -f compose.prod.yaml'
```

## 1. First-time VPS setup

1. Clone both repos next to each other (a deploy key or HTTPS token with read access if they're
   private), on the deploy branch:
   ```sh
   sudo install -d -o $USER /srv/lijstr && cd /srv/lijstr
   git clone -b v3 git@github.com:Stoux/LijstrBackend.git lijstr-backend
   git clone -b v3 git@github.com:Stoux/LijstrFrontend.git lijstr-frontend
   ```
2. The proxy's network name: `docker inspect <nginx-proxy container> --format '{{json .NetworkSettings.Networks}}'`.
3. `.env`: `cd lijstr-backend/deploy && cp .env.prod.example .env && chmod 600 .env`, then fill it
   in (section 2). It's gitignored, `git pull` leaves it alone.
4. A temporary host name (e.g. `v3.lijstr.nl`, an A record to the VPS) as `LIJSTR_HOST`. No
   basic auth in front of it: accounts are invite-only. Then deploy (section 3); the first build
   takes a few minutes, later ones reuse Docker's and Gradle's caches.

## 2. `.env` values

| Name | Value |
|---|---|
| `LIJSTR_HOST` | public host, no scheme; becomes `LIJSTR_PUBLIC_URL=https://…` (mail links, passkeys) |
| `LIJSTR_VIRTUAL_HOSTS` | empty before cutover; at cutover `lijstr.nl,api.lijstr.nl,www.lijstr.nl` |
| `LETSENCRYPT_EMAIL` | for acme-companion (empty if it has a `DEFAULT_EMAIL`) |
| `PROXY_NETWORK` | the proxy's network (default `nginx-proxy`) |
| `LIJSTR_WEB_CONTEXT` | the frontend checkout relative to `deploy/` (default `../../lijstr-frontend`) |
| `LIJSTR_BRANCH` | the branch `deploy.sh` pulls in both repos (default `v3`; `master` after cutover) |
| `LIJSTR_DB_USER`, `LIJSTR_DB_PASSWORD` | new values, `openssl rand -hex 24` |
| `LIJSTR_APP_KEY` | **Required** (compose refuses to start without it). `openssl rand -base64 48`. Encrypts media server keys and signs movie night guest tokens; unset, media server keys can't be stored and guest tokens die with every restart. **Never change it after launch** |
| `TMDB_API_KEY` | the **rotated** TMDB key (cutover step 4) |
| `MDBLIST_API_KEY` | optional, off when empty |
| `POSTMARK_TOKEN`, `LIJSTR_MAIL_FROM` | Postmark server token; `Lijstr <noreply@lijstr.nl>` |
| `SENTRY_DSN` | backend project DSN; release = the deployed backend commit (`deploy.sh` writes it) |
| `LIJSTR_SENTRY_DSN_WEB` | frontend project DSN, baked into the web build |
| `VAPID_PUBLIC_KEY`, `VAPID_PRIVATE_KEY` | web push keys (`npx web-push generate-vapid-keys`); keep them stable, subscriptions depend on them |
| `LIJSTR_JOBS_ENABLED` | `true` (nightly catalog jobs) |
| `LIJSTR_ALLOW_PRIVATE_HOSTS` | `false` on the VPS. Media server URLs must then resolve to public addresses only (no loopback, private, link-local, CGNAT/Tailscale, multicast), checked before every call, and redirects aren't followed. Set `true` only for a Lijstr on the same home network as its Jellyfin/Plex: that also lets an owner point a connection at anything on that network |
| `LIJSTR_JAVA_OPTIONS` | extra JVM flags, normally empty |

## 3. Deploying

Wait for green CI on the commits (GitHub only checks: tests, lint, and that both images build;
nothing is pushed anywhere), then on the VPS:

```sh
/srv/lijstr/lijstr-backend/deploy/deploy.sh
```

It refuses when a checkout has local changes, then: `git pull --ff-only` of `LIJSTR_BRANCH` in
both repos, `docker compose build --pull`, `up -d`, waits for the backend (Flyway migrates on start)
and web healthchecks, then `/api/v1/ping` through `web`. It prints both commits it went from and to,
and the exact rollback command. One deploy at a time (a lock file).

Disk: every build leaves the previous images dangling and grows the build cache. Now and then:
`docker image prune -f && docker builder prune -f --keep-storage 5GB`.

## 4. Rolling back

`deploy.sh` prints it after every deploy; in general:

```sh
git -C /srv/lijstr/lijstr-backend checkout <previous commit>
git -C /srv/lijstr/lijstr-frontend checkout <previous commit>
/srv/lijstr/lijstr-backend/deploy/deploy.sh --no-pull     # build and start what's checked out
# later, back on the branch: deploy.sh (it checks the branch out again)
```

Flyway only migrates forward: an older backend on a newer schema works as long as the migrations in
between only added things. If one didn't, restore the dump taken before the deploy (section 5).

## 5. Backups

The `backup` service writes a `pg_dump` every night at 02:30 to `LIJSTR_BACKUP_DIR` (default
`deploy/backups/`, `lijstr-<date>-<time>.dump`) and deletes the ones older than
`LIJSTR_BACKUP_KEEP_DAYS` (14). **Put that folder in the server's own backups**, not the
`lijstr-v3_db-data` volume: a copy of a running Postgres's data folder may not start again, a dump
always restores. Before risky steps (cutover, a big migration) take one by hand:

```sh
dc exec backup sh /backup.sh now          # writes backups/lijstr-<date>-<time>.dump
dc logs backup | tail                     # "backup: wrote ..." every night
# restore:
dc stop backend
dc exec -T db sh -c 'pg_restore -U "$POSTGRES_USER" -d lijstr --clean --if-exists' < backups/<file>.dump
dc start backend
```

Memory: the backend is capped at `LIJSTR_BACKEND_MEMORY` (1536m; the JVM takes 75% as heap),
Postgres at `LIJSTR_DB_MEMORY` (512m), web at 128m. Lijstr with the full import uses about 450 MB of
heap and a 50 MB database, so there's room; raise them in `.env` if the VPS has plenty.

## 6. Importing into production

The importer is the backend image under the `import` profile, run once with `dc run`. It reads the
old MySQL dump from a throwaway MySQL container on the `app` network.

```sh
# the old site's live database, dumped without printing its password. Keep utf8mb4: mysqldump's
# default writes every emoji as `?`, for good
docker exec <old mysql container> sh -c 'exec mysqldump -uroot -p"$MYSQL_ROOT_PASSWORD" --default-character-set=utf8mb4 --single-transaction lijstr' | gzip > lijstr-old.sql.gz
gunzip -c lijstr-old.sql.gz | head -20 | grep 'SET NAMES'     # must say utf8mb4

# a throwaway MySQL with that dump (and the 2014 one as `lijstr2014`)
IMPORT_PW=$(openssl rand -hex 16)
docker run -d --name lijstr-import-mysql --network lijstr-v3_app -e MYSQL_ROOT_PASSWORD="$IMPORT_PW" mysql:8.0
sleep 30
docker exec lijstr-import-mysql sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" -e "create database lijstr; create database lijstr2014"'
gunzip -c lijstr-old.sql.gz | docker exec -i lijstr-import-mysql sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" lijstr'
gunzip -c server-stoux-nl-film-db_2025-12-01.sql.gz | docker exec -i lijstr-import-mysql sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" lijstr2014'

# reports list usernames: they stay on the server, delete them once read
install -d -m 777 import-reports
lijstr_import() {
  dc run --rm -e LIJSTR_JOBS_ENABLED=false -e LIJSTR_IMPORT_MYSQLPASSWORD="$IMPORT_PW" \
    -v "$PWD/import-reports:/reports" backend \
    --spring.profiles.active=import \
    --lijstr.import.mysql-url=jdbc:mysql://lijstr-import-mysql:3306/lijstr \
    --lijstr.import.site2014-url=jdbc:mysql://lijstr-import-mysql:3306/lijstr2014 \
    --lijstr.import.report-dir=/reports "$@"
}
```

**Pre-warm** (weeks before cutover, any recent dump): only the catalog, no user data. All films are
matched on TMDB and stored under their old ids, so the final run only reuses them.

```sh
lijstr_import --lijstr.import.run=true --lijstr.import.catalog-only=true
```

**Final user import** (cutover step 6): wipes and rebuilds all user data from the dump, the catalog
stays. Exit code 0 means the report is clean (a dump without a single emoji isn't). Then the 2014 series on top.
Each 2014 table goes to the user with that username, else the one user with that first name; a table
without a match is skipped. Leave out the person who left the group with
`--lijstr.import.site2014-skip=<2014 table prefix>` (comma-separated for more), and only if a table
matches the wrong user or nobody, add `--lijstr.import.site2014-people.<prefix>=<user id>`. Check
the report: "people mapped" 4, "shows" 100. The prefixes are the 2014 table names without `serie`
(the plain `serie` table is the show list, not a person):

```sh
docker exec lijstr-import-mysql sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" -N -e "show tables like \"%serie\"" lijstr2014'
```

Rehearsed locally on 21 Dec with the 17 Dec dumps: pre-warm 2 minutes, final import and 2014 run
under a minute, both reports clean.

```sh
dc stop backend
lijstr_import --lijstr.import.run=true
lijstr_import --lijstr.import.run2014=true --lijstr.import.site2014-skip=<prefix>
dc start backend
```

Both runs print a summary and write a markdown report to `import-reports/`. Unmatched films land in
Admin → Unmatched. Clean up afterwards:

```sh
docker rm -f lijstr-import-mysql && rm lijstr-old.sql.gz && unset IMPORT_PW
```

## 7. Cutover checklist

From `build-plan.md`. Old URLs (step 7) and the old API host (step 8) are already handled by the
`web` image; they work as soon as the hosts point at it.

- [ ] **1. Ready.** All milestones done, gates green in both repos, the latest commits deployed
  with `deploy.sh` on the temporary host (sections 1 and 3).
- [ ] **2. Dry run locally.** Fresh dump of the live site (the command in section 6), import into a scratch database, report
  clean:
  ```sh
  LIJSTR_DB_URL=jdbc:postgresql://127.0.0.1:5432/lijstr_v3_dryrun ./gradlew bootRun \
    --args='--spring.profiles.active=import --lijstr.import.run=true'
  ```
- [ ] **3. Pre-warm production.** Section 6, `--lijstr.import.catalog-only=true`.
- [ ] **4. Rotate keys** that sat in the old `java-17` history: JWT secret, Mailgun, TMDB, MAF,
  OMDb, the admin password. New TMDB key into `.env`, then `dc up -d backend`. Postmark: sender
  domain verified (DKIM + Return-Path DNS records) well before the date; send a test mail
  (password reset to yourself).
- [ ] **5. Announce** the date to the group.
- [ ] **6. Freeze and final import.** Dump first, then make the old database read-only, dump
  again, import:
  ```sh
  dc exec -T db sh -c 'pg_dump -U "$POSTGRES_USER" -Fc lijstr' > pre-cutover.dump
  docker exec <old mysql container> sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" -e "SET GLOBAL super_read_only = ON"'
  ```
  Then section 6: final dump, `dc stop backend`, `--lijstr.import.run=true`, the 2014 run,
  `dc start backend`. Check the report and a few accounts in the app.

  The old site had no series permission, so the import only gives `movies`. Turn on Series per
  person in Admin → Users; until then they get "geen toegang" on Series and don't see their 2014
  hints.
- [ ] **7. Old URLs.** Built into `web`; after step 8 spot-check:
  ```sh
  for p in /movies/1 /movies /outstanding /collections /dashboard /dashboard/login; do
    curl -s -o /dev/null -w "$p %{http_code} %{redirect_url}\n" https://lijstr.nl$p; done
  ```
- [ ] **8. Switch hosts.** Same VPS, so DNS stays; the hosts move between containers. Remove
  `lijstr.nl`, `api.lijstr.nl` and `www.lijstr.nl` from the old site's `VIRTUAL_HOST` /
  `LETSENCRYPT_HOST` and recreate its containers (nginx-proxy load-balances a host over every
  container that claims it, so the old ones must let go first). Then in `.env`:
  `LIJSTR_HOST=lijstr.nl`, `LIJSTR_VIRTUAL_HOSTS=lijstr.nl,api.lijstr.nl,www.lijstr.nl`, and:
  ```sh
  dc up -d     # recreates backend (new public URL) and web (new hosts)
  curl -sI https://api.lijstr.nl/anything | grep -i location   # → https://lijstr.nl/anything
  ```
  Watch Sentry and Admin → Jobs for the first days. After a few months drop `api.lijstr.nl` from
  `LIJSTR_VIRTUAL_HOSTS` and DNS.
- [ ] **9. Re-invite** the accounts that stayed disabled (Admin → Users; Leon picks per person).
- [ ] **10. Shut the old site down** (`docker compose down` in its folder; keep its last dump).
  Close the Mailgun account and remove its DNS records.
- [ ] **11. Repos.** In both repos (the old frontend's default branch is `dev`, tag that one there):
  ```sh
  git fetch origin && git tag legacy-final origin/master && git push origin legacy-final
  git push --force origin origin/v3:master      # v3 becomes master
  git push origin --delete shows show-2.0 java-17
  ```
  Set `master` as the default branch on GitHub, point CI at it (`branches: [master]` and the
  `refs/heads/v3` checks in both `ci.yml` files), and on the VPS set `LIJSTR_BRANCH=master` in
  `.env` before the next `deploy.sh`.
