# Lijstr v3 runbook

Production runs as its own compose project (`lijstr-v3`) on the VPS, next to the old site, behind
the existing jwilder **nginx-proxy** (+ acme-companion). Three containers:

| Service | Image | Networks | Notes |
|---|---|---|---|
| `web` | `ghcr.io/stoux/lijstr-web:<tag>` | `app`, proxy network | nginx: the Angular build, `/api` to the backend, security headers, old-URL 301s |
| `backend` | `ghcr.io/stoux/lijstr-backend:<tag>` | `app`, `data` | Spring on 8090, Actuator on 8091 (never published); Flyway migrates on start |
| `db` | `postgres:18` | `data` (internal, no way out) | volume `lijstr-v3_db-data` |

Nothing publishes a port; only nginx-proxy reaches `web`. Logs are json-file, 5 × 10 MB per
container. Everything restarts `unless-stopped`.

Commands below run in the deploy folder on the VPS (`$DEPLOY_PATH`, e.g. `/srv/lijstr-v3`), and
`dc` is short for `docker compose -f compose.prod.yaml`:

```sh
cd /srv/lijstr-v3 && alias dc='docker compose -f compose.prod.yaml'
```

## 1. First-time VPS setup

1. Folder and deploy user (a user in the `docker` group, used by CI over SSH):
   ```sh
   sudo install -d -o deploy -g deploy /srv/lijstr-v3
   # CI's public key (the private half is the DEPLOY_SSH_KEY secret):
   ssh-keygen -t ed25519 -N '' -C lijstr-deploy -f lijstr-deploy   # on your own machine
   # append lijstr-deploy.pub to ~deploy/.ssh/authorized_keys on the VPS
   ```
2. The files: the first CI deploy copies `compose.prod.yaml`, `remote-deploy.sh` and
   `.env.prod.example` (every backend deploy does). Before that, copy them by hand:
   ```sh
   scp deploy/compose.prod.yaml deploy/remote-deploy.sh deploy/.env.prod.example deploy@<vps>:/srv/lijstr-v3/
   ```
3. The proxy's network name: `docker inspect <nginx-proxy container> --format '{{json .NetworkSettings.Networks}}'`.
4. `.env`: `cp .env.prod.example .env && chmod 600 .env`, then fill it in (section 2).
5. If the GHCR packages are private: `docker login ghcr.io -u stoux` with a classic token that only
   has `read:packages`.
6. A temporary host name (e.g. `v3.lijstr.nl`, an A record to the VPS) as `LIJSTR_HOST`, plus the
   pre-launch protection below. Then:
   ```sh
   dc up -d && dc ps          # all three healthy after ~1 min
   dc exec -T web wget -qO- http://127.0.0.1/api/v1/ping
   ```

### Pre-launch protection (basic auth)

nginx-proxy puts basic auth on a host when a file named after it exists in its htpasswd folder
(`/etc/nginx/htpasswd/<VIRTUAL_HOST>` inside the proxy container, usually a mounted volume:
`docker inspect <nginx-proxy> --format '{{json .Mounts}}'`; add the mount if it isn't there).

```sh
printf 'preview:%s\n' "$(openssl passwd -apr1)" > <htpasswd folder>/v3.lijstr.nl
dc restart web        # nginx-proxy rebuilds its config on container events
```

Tested with nginx-proxy 1.7: 401 without, 200 with credentials, and the app's own 401s don't
trigger a second prompt (the backend sends no `WWW-Authenticate`). Remove the file and restart
`web` at launch.

## 2. `.env` values

| Name | Value |
|---|---|
| `LIJSTR_HOST` | public host, no scheme; becomes `LIJSTR_PUBLIC_URL=https://…` (mail links, passkeys) |
| `LIJSTR_VIRTUAL_HOSTS` | empty before cutover; at cutover `lijstr.nl,api.lijstr.nl,www.lijstr.nl` |
| `LETSENCRYPT_EMAIL` | for acme-companion (empty if it has a `DEFAULT_EMAIL`) |
| `PROXY_NETWORK` | the proxy's network (default `nginx-proxy`) |
| `LIJSTR_BACKEND_TAG`, `LIJSTR_WEB_TAG` | written by `remote-deploy.sh`; `v3` to start |
| `LIJSTR_DB_USER`, `LIJSTR_DB_PASSWORD` | new values, `openssl rand -hex 24` |
| `LIJSTR_APP_KEY` | **Required** (compose refuses to start without it). `openssl rand -base64 48`. Encrypts media server keys and signs movie night guest tokens; unset, media server keys can't be stored and guest tokens die with every restart. **Never change it after launch** |
| `TMDB_API_KEY` | the **rotated** TMDB key (cutover step 4) |
| `MDBLIST_API_KEY` | optional, off when empty |
| `POSTMARK_TOKEN`, `LIJSTR_MAIL_FROM` | Postmark server token; `Lijstr <noreply@lijstr.nl>` |
| `SENTRY_DSN` | backend project DSN; release = the image tag |
| `VAPID_PUBLIC_KEY`, `VAPID_PRIVATE_KEY` | web push keys (`npx web-push generate-vapid-keys`); keep them stable, subscriptions depend on them |
| `LIJSTR_JOBS_ENABLED` | `true` (nightly catalog jobs) |
| `LIJSTR_ALLOW_PRIVATE_HOSTS` | `false` on the VPS. Media server URLs must then resolve to public addresses only (no loopback, private, link-local, CGNAT/Tailscale, multicast), checked before every call, and redirects aren't followed. Set `true` only for a Lijstr on the same home network as its Jellyfin/Plex: that also lets an owner point a connection at anything on that network |
| `LIJSTR_JAVA_OPTIONS` | extra JVM flags, normally empty |

## 3. GitHub: deploys from CI

Both repos: on a push to `v3`, CI builds and pushes the image (`:v3` and `:<sha>`), then the
**Deploy** job waits for approval on the `production` environment. Approve it and it SSHes in and
runs `remote-deploy.sh backend|web <sha>`: pin the tag in `.env`, pull, restart only that service,
wait for its healthcheck, then for `/api/v1/ping` through `web`. The backend deploy also copies the
current `compose.prod.yaml` and script first. Deploys queue, never cancel each other.

Set up once per repo (Settings → Environments → `production`): required reviewer **Leon**,
deployment branches `v3`, and these environment secrets:

| Secret | Value |
|---|---|
| `DEPLOY_HOST` | VPS host name or IP |
| `DEPLOY_USER` | `deploy` |
| `DEPLOY_SSH_KEY` | the private key from step 1.1 |
| `DEPLOY_PATH` | `/srv/lijstr-v3` |
| `DEPLOY_KNOWN_HOSTS` | `ssh-keyscan -t ed25519 <vps>` output (pins the host key) |

The frontend repo also keeps its repo secret `LIJSTR_SENTRY_DSN_WEB` (baked into the image).

The deploy job is skipped until the **repo variable** `DEPLOY_ENABLED` is `true` (Settings →
Secrets and variables → Actions → Variables), in both repos. Set it once the VPS, the
environment and its secrets exist; until then CI only builds and pushes images.

## 4. Rolling back

Every pushed commit has an image `:<sha>`. Either run **Actions → Deploy → Run workflow** with the
previous sha, or on the VPS:

```sh
./remote-deploy.sh backend <previous sha>     # or: web <previous sha>
```

The script prints the tag it replaced. Flyway only migrates forward: an older backend on a newer
schema works as long as the migrations in between only added things. If one didn't, restore the
dump taken before the deploy (section 5).

## 5. Backups

The server's own backups cover it; add the volume `lijstr-v3_db-data` (or its folder under
`/var/lib/docker/volumes/`) to them. Before risky steps (cutover, a big migration) take a dump too:

```sh
dc exec -T db sh -c 'pg_dump -U "$POSTGRES_USER" -Fc lijstr' > lijstr-$(date +%F-%H%M).dump
# restore: dc stop backend && dc exec -T db sh -c 'pg_restore -U "$POSTGRES_USER" -d lijstr --clean --if-exists' < file.dump && dc start backend
```

## 6. Importing into production

The importer is the backend image under the `import` profile, run once with `dc run`. It reads the
old MySQL dump from a throwaway MySQL container on the `app` network.

```sh
# the old site's live database, dumped without printing its password
docker exec <old mysql container> sh -c 'exec mysqldump -uroot -p"$MYSQL_ROOT_PASSWORD" --single-transaction lijstr' | gzip > lijstr-old.sql.gz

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
stays. Exit code 0 means the report is clean. Then the 2014 series on top (one
`--lijstr.import.site2014-people.<2014 table prefix>=<user id>` per person, people not listed are
skipped):

```sh
dc stop backend
lijstr_import --lijstr.import.run=true
lijstr_import --lijstr.import.run2014=true --lijstr.import.site2014-people.<prefix>=<user id> ...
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

- [ ] **1. Ready.** All milestones done, gates green in both repos, the latest images deployed by
  CI on the temporary host behind basic auth (sections 1 and 3).
- [ ] **2. Dry run locally.** Fresh dump of the live site, import into a scratch database, report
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
- [ ] **7. Old URLs.** Built into `web`; after step 8 spot-check:
  ```sh
  for p in /movies/1 /movies /outstanding /collections /dashboard /dashboard/login; do
    curl -s -o /dev/null -w "$p %{http_code} %{redirect_url}\n" https://lijstr.nl$p; done
  ```
- [ ] **8. Switch hosts.** Same VPS, so DNS stays; the hosts move between containers. Remove
  `lijstr.nl`, `api.lijstr.nl` and `www.lijstr.nl` from the old site's `VIRTUAL_HOST` /
  `LETSENCRYPT_HOST` and recreate its containers (nginx-proxy load-balances a host over every
  container that claims it, so the old ones must let go first). Then in `.env`:
  `LIJSTR_HOST=lijstr.nl`, `LIJSTR_VIRTUAL_HOSTS=lijstr.nl,api.lijstr.nl,www.lijstr.nl`, remove
  the basic auth file, and:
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
  Set `master` as the default branch on GitHub, then point CI at it: `branches: [master]`, the
  `refs/heads/v3` checks and the image tags in both `ci.yml` files, and the `production`
  environment's deployment branch.
