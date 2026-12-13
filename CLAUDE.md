# Lijstr backend (v3)

Kotlin 2.5 on Java 25, Spring Boot 4.2 (MVC, virtual threads), Spring Modulith, Postgres 18 via
Flyway + jOOQ, springdoc. Gradle Kotlin DSL with a version catalog (`gradle/libs.versions.toml`).
Frontend: LijstrFrontend (Angular), same origin via `/api`.

## Commands

| What                                                              | Command                                                  |
| ----------------------------------------------------------------- | -------------------------------------------------------- |
| Run locally (DBngin db `lijstr_v3`, API 8090, Actuator 8091)      | `./gradlew bootRun --args='--spring.profiles.active=local'` |
| All gates (ktlint, detekt, tests, OpenAPI, Kover verify)          | `./gradlew check`                                        |
| Fix formatting                                                    | `./gradlew ktlintFormat`                                 |
| One test class                                                    | `./gradlew test --tests 'nl.lijstr.SomeTest'`            |
| Write `build/openapi.json` (frontend runs `pnpm api:sync`)        | `./gradlew openApi`                                      |
| Regenerate jOOQ from the migrations (also runs on compile)        | `./gradlew generateJooq`                                 |
| Image (builds from source, own Postgres for codegen)              | `docker build .`                                         |
| Full stack (needs `.env`, web on http://127.0.0.1:8088)           | `docker compose up --build`                              |
| Deploy (on the VPS, see `deploy/RUNBOOK.md`)                      | `deploy/deploy.sh`                                       |

Docker must run: jOOQ codegen and tests use Testcontainers Postgres 18. Gradle itself runs on
Java 25 (`gradle/gradle-daemon-jvm.properties`), provisioned automatically.

**Always validate before calling something done:** `./gradlew check`. All at zero: no
`@Suppress`, detekt or ktlint baselines, `@Disabled` tests or lowered Kover bounds. Fix the cause.
Kover enforces 80 % lines on `nl.lijstr.importer..`, `..calculation..` and `..permission..`.

## Code rules

- Modules are the packages under `nl.lijstr` (`identity`, `groups`, `catalog`, `opinions`,
  `watching`, `lists`, `social`, `integrations`, `movienight`, `stats`, `admin`, `importer`),
  each with a `ModuleInfo` marker. `platform` is the open module for shared infrastructure
  (errors, mail, web, generated jOOQ in `nl.lijstr.platform.jooq`). `ModularityTests`
  enforces the boundaries; cross-module calls go through a module's API or events.
- A module owns its tables. Schema changes are new Flyway files
  `V<yyyyMMddHHmm>__<module>_<what>.sql` in `src/main/resources/db/migration` (one module per
  file, never edit an applied one), conventions in `data-model.md`: snake_case, `bigint` identity
  ids, `timestamptz`, text + check for enums, `touch_updated_at()` trigger on mutable tables.
- Who sees whose data in a group: always `VisibilityService` (`nl.lijstr.groups.permission`),
  never a hand-rolled membership check. The current user: `CurrentUsers` (permissions read fresh).
- Mail goes through `Mailer` (Postmark with `POSTMARK_TOKEN`, else SMTP/Mailpit); templates use
  `MailLayout`, NL + EN by the user's `ui_lang`.
- Controllers get `/api/{version}` prefixed automatically (Spring API versioning, current `v1`);
  map paths like `@GetMapping("/titles")`. English, plural API paths.
- Errors: throw `ApiException(ErrorCode.X)`; new codes are new `ErrorCode` entries (snake_case,
  never renamed, the frontend translates by them). Everything becomes a ProblemDetail with
  `errorCode`; validation adds `fieldErrors`.
- Security is deny by default (`identity.auth.SecurityConfiguration`): every public route is
  listed there, the rest needs a login. Check permissions in code (`requirePermission`), never
  roles.
- `importer` beans carry `@Profile(IMPORT_PROFILE)`; the module is deleted after cutover.
- English identifiers; Dutch only in user-facing strings (and those mostly live in the frontend).
- Terse "why" comments, no meta-comments, leave existing comments alone. No em dashes anywhere.
- Config via the env vars in `.env.example` only; unset optional values (Sentry, Postmark) mean
  "off", never a crash. JSON logs everywhere except the `local` profile.

## Workflow

- The workspace with goals, research, mockups and dumps is
  `/Users/leon/Stuff/lijstr-backend-v2/.audit/` (gitignored). Features start from a
  `.audit/goals/*.md`; the plan of record is `lijstr-rework.md`, `data-model.md`,
  `calculations.md` and `import-mapping.md`.
- Product choice not covered by the docs? Ask with AskUserQuestion, don't pick silently.
- Porting legacy code (`~/Stuff/lijstr-backend-legacy`, Java) is fine when it makes sense, but go
  for the current, clean approach.
- Never put real users' names, e-mails or comments from the dumps into code, fixtures or logs.
- Team agents: read `/Users/leon/Stuff/lijstr-backend-v2/.audit/team/README.md` first.

## Commits

Direct commits on `v3`, small and green. Full English, short and plain in Leon's voice ("Add the
ping endpoint"), no conventional prefixes, no `Co-Authored-By` or any AI attribution.
