# CampusWari Docker setup: status

Locked: 2026-12-07, 17:17 IST. Nothing below has been run end to end on your machine. Everything marked "tested" was tested only in a scratch folder with fake keys and fake SILO values.

## Goal

Dockerise the Spring Boot API (it already runs locally with the `local` profile on Postgres 17, Java 21, Spring Boot 4.0.0).

Wanted by you:
- A one-time script a person runs to create the `.env`. Docker never runs or copies it.
- The container checks for JWT signing keys and generates them only if they do not exist, never overwriting.
- Only `application.yaml` and `application-prod.yaml` end up in the image (not `application-local.yaml`).
- The finished `.env` can be uploaded to the host separately, never committed to git or baked into the image.

## Where things stand

| Item | State |
|---|---|
| `Dockerfile`, `compose.yaml`, original `docker-entrypoint.sh` | Yours, unchanged. Never built or started. |
| `make_environment.sh` (bash) | Superseded. You ran it twice; it stopped on `MEDIA_MODE=memory` and threw your answers away. |
| `make_environment.py` v1 | Per-field validation, `!` to keep a bad value, `.env.partial` on Ctrl-C. Tested in scratch. Not confirmed run on your machine. |
| `make_environment.py` v2 and `docker-entrypoint.sh` v2 | Reads the JWT PEMs, the SILO key JSON and the anonymous-prefix policy from locations you give, and writes them into `.env`. The entrypoint decodes JWT keys from `.env`, else reuses `/app/secrets`, else generates. Tested in scratch only. **You said "No, not what I want". The reason is not recorded.** Treat v2 as not accepted. |
| `.env` with real values | Not created. |
| `docker compose up --build` | Never run. |

## What is not verified (assumptions I made)

1. **How the app reads the JWT keys.** `application.yaml` gives `private-key: ${JWT_PRIVATE_KEY}` and `file:./secrets/...` paths. I assumed an absolute `file:/tmp/.../ec-private.pem` works the same. I have not seen `JwtKeyProvider.java`.
2. **`generate-keys.sh`.** I have not seen it. I assumed it writes `secrets/ec-private.pem` and `secrets/ec-public.pem` relative to `/app`.
3. **The anonymous-prefix variable.** `application.yaml` has no setting for the prefix. v2 writes `MEDIA_PUBLIC_PREFIX`, which is a guess and may be ignored by the app.
4. **`ProductionSafetyCheck`.** I have not seen it. My checks (https-only origins, `smtp`, `s3`) come from the README and `env.example`, not from the code.
5. **Supabase.** The pooler host and region were never given. A direct `db.<ref>.supabase.co` connection was typed twice.

## Risks

**Secrets (the repo is public)**
- The Gmail app password and the local DB password are in `src/main/resources/application-local.yaml`. That file is inside `src/`, so `COPY src src` puts it into the jar and therefore into the image unless `.dockerignore` excludes it.
- The Supabase database password was pasted into the chat.
- `secrets/` holds `app_passwords.txt`, `campuswari-api.txt`, the SILO keys and the JWT keys. Check `git log --all -- secrets` to see whether any of it was ever committed.
- Under v2 the **JWT private key lives in `.env`**. Losing or committing that file exposes it, and rotating it signs everyone out.
- You planned to rotate the Gmail, Supabase and SILO secrets after it works. Do not skip that.

**Build context**
- The ignore file is named `dockerignore`, not `.dockerignore`, so Docker ignores it. `target/`, `secrets/`, `zip/`, `FRONTEND/` and `docs/` all go into the build context.

**Database**
- The direct Supabase host is IPv6 only and often unreachable from a plain Debian box. Use the session pooler: host from Supabase under Connect, user `postgres.<project-ref>`, `?sslmode=require`.
- A fresh Supabase database means Flyway creates migrations V1 to V7 from empty. Your local data does not carry over.

**Media**
- The anonymous-prefix policy allows anyone to `PutObject` and `DeleteObject` under `public-media-5301478fd308/`, not just read. Keep that only if your SILO host requires it.
- `MEDIA_MODE=memory` is refused by the `prod` profile. You typed it on purpose at one point; the intent was not settled (run without SILO? then use `secrets/silo/dummykey.json` with `s3` mode, uploads will fail).
- Changing the JWT key signs everyone out. If the container generates a new pair on each start (no mounted secrets and none in `.env`), sessions die on every restart.

**Compose**
- `compose.yaml` reads `.env` from its own folder. If the script and `.env` move to the project root, `env_file:` must become `../.env`.
- `user: "${UID:-1000}:${GID:-1000}"`: `UID` is usually not exported by bash, so this falls back to 1000. That is fine only if your Debian user is 1000.
- `network_mode: host` is Linux only. Ports 8080 (API) and 8081 (actuator) are used on the host.
- Two copies of `docker-entrypoint.sh` exist (root and `deploy/`). The Dockerfile uses the root one only. Delete the `deploy/` copy so nobody edits the wrong one.

## What it needs to continue

**Decisions from you**
1. What was wrong with v2? (Keys in `.env`? Prompts for file locations? Prefix handling? Script location or behaviour?) This decides whether v2 is kept, trimmed or replaced.
2. Where should the JWT keys live in the end: in `.env` as base64, or as files in a mounted `secrets/` folder?
3. Database target for the first run: local Postgres, or Supabase (give the pooler host and region)?
4. Do you want to run with real SILO or the dummy key for the first start?

**Files to attach next time**
- `JwtKeyProvider.java` and `JwtConfig.java` (how keys are loaded)
- `generate-keys.sh`
- `MediaProperties.java` and `docs/dev_log/PATCHES/patch-15-public-media.md` (the prefix setting)
- `ProductionSafetyCheck.java`
- `.gitignore`
- `docs/silo-setup.md`

**Before the first build**
1. Rename `dockerignore` to `.dockerignore` and list `src/main/resources/application-local.yaml`, `secrets`, `target`, `zip`, `FRONTEND`, `docs`, `.env`, `.env.*`.
2. Delete `deploy/docker-entrypoint.sh`.
3. Confirm `.env` and `secrets/` are gitignored: `git check-ignore -v .env secrets/ec-private.pem`.
4. Create `.env` with the script and note which parts the container reads.

**Then run and check**
```bash
docker compose -f deploy/compose.yaml up --build -d
docker compose -f deploy/compose.yaml logs -f --tail 50
```
Expect in the logs: an `[entrypoint]` line about JWT keys, the profile `prod`, Flyway validating 7 migrations, and `Started CampusWari...`. Then check `curl -fsS http://localhost:8081/actuator/health/readiness` and a request through `http://localhost:8080`.

**After it works**
- Rotate the Gmail app password, the Supabase password and the SILO keys.
- Update `docs/docker/status.md` and the "Deployment" row in `README.md` (it still says "Not yet run end to end").
