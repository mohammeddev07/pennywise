---
name: verify-pennywise
description: Launch the real Pennywise API with a fresh Postgres, drive it over HTTP the way the mobile app does (signup, login, books, categories, transactions, balance, Swagger, CORS), and keep the responses as evidence. Use to prove an endpoint, security, or configuration change works on the running app, or to reproduce an API bug before fixing it.
---

# Verify Pennywise

Unit and integration tests mock the HTTP edge, the security chain, and Spring configuration in
places. This skill runs the built jar against a throwaway Postgres with authentication on, and
records every request and response. Everything goes through one script:
`.claude/skills/verify-pennywise/verify.sh`.

## Launch

```sh
.claude/skills/verify-pennywise/verify.sh launch
```

Builds `build/libs/pennywise-0.0.1-SNAPSHOT.jar` on JDK 21, starts `postgres:16-alpine` on a free
local port, runs Flyway from an empty database, and starts the app with `ENV=verify` (auth on),
`PORT=0` (free port), and a random JWT secret. Ready means the health endpoint reports `UP`, not
that the process exists. Takes about 7 seconds with a warm Gradle cache. Two checkouts can each
launch their own instance; ports and container names never collide.

Inside the Claude Code sandbox, Gradle cannot write `~/.gradle` and the app cannot bind a port.
Run launch, drive, and cleanup outside the sandbox.

## Doctor

```sh
.claude/skills/verify-pennywise/verify.sh doctor
```

Read-only. Checks the app process, the Postgres container, that the jar is newer than every file
in `src/main` (otherwise you would verify old code), and health `UP`. Every drive runs it first.
After any surprising result, run it again before trusting another drive.

## Drive

```sh
.claude/skills/verify-pennywise/verify.sh drive ledger    # signup, login, me, book, category,
                                                          # transaction, list, balance, 401 path
.claude/skills/verify-pennywise/verify.sh drive swagger   # api-docs, Swagger UI, its spec URL
.claude/skills/verify-pennywise/verify.sh drive cors      # browser preflight on an authed route
```

Each prints `PASS` or `FAIL` lines and exits non-zero on any `FAIL`. To prove a new endpoint, add a
`drive_<feature>` function to `verify.sh` that calls it through `call`, asserts with `expect`, and
checks a side effect (a read-back), not only a status code.

## Evidence

`build/verify-evidence/<run>/<feature>/` holds `<step>.request`, `.status`, `.headers`, `.body`,
`doctor.txt`, and `verdict.txt` for every call. Quote `verdict.txt` and the relevant bodies in your
report. The proof standard: the real user path (no test-only endpoints), the action and the
resulting state, and a side effect read back.

## Cleanup

```sh
.claude/skills/verify-pennywise/verify.sh cleanup
```

Stops only the process ID and container that `launch` recorded, never by name pattern. Evidence
stays. Run it after every failed iteration too.

## Known state

On `develop` at `557439d`, `drive swagger` fails: Swagger UI is configured to load
`/api/openapi/pennywise-v1.yaml`, and that URL returns 401 with authentication on. That's
the "Swagger UI broken" gap in `PROJECT_STATUS.md`, reproduced on the running app.
