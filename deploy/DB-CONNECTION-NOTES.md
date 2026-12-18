# DB connection change: direct host to Supabase Session pooler

Date: 2026-12-17

## Problem

`.env` pointed at the direct Supabase host `db.uupopeoahknazqypjgbo.supabase.co`.
That host has only an IPv6 address. It worked from the Debian host, but a Docker
container on the default network has no IPv6 route, so the app could not connect.

Evidence (check run inside `python:3.12-slim`):

    3. TCP connect
      FAIL  cannot reach db.uupopeoahknazqypjgbo.supabase.co:5432: [Errno 101] Network is unreachable

## Fix

Switched to the Session pooler, which has IPv4. Only `DB_URL` and `DB_USER` changed.

| Setting   | Before                                          | After                                                     |
|-----------|-------------------------------------------------|-----------------------------------------------------------|
| `DB_URL`  | `jdbc:postgresql://db.<ref>.supabase.co:5432/postgres?sslmode=require` | `jdbc:postgresql://aws-0-ap-northeast-1.pooler.supabase.com:5432/postgres?sslmode=require` |
| `DB_USER` | `postgres`                                      | `postgres.uupopeoahknazqypjgbo` (`postgres.<project-ref>`) |

`DB_PASSWORD` is unchanged. Port stays 5432 (session mode), not 6543.

## What we learned on the way

- `aws-1-ap-northeast-1` failed with `tenant/user postgres.<ref> not found`.
  `aws-0-ap-northeast-1` worked. Each project lives on only one prefix, so copy
  the host exactly from Supabase: Connect, then Session pooler.
- The pooler user must be `postgres.<project-ref>`. With the direct host it must
  be plain `postgres`. The two are not interchangeable.

## `check_db.py` changes

- All checks now run over one connection (one login) instead of one per query.
- Login timeout raised from 5 s to 10 s; a timed-out login is retried once.
- Warns when the host resolves only to IPv6 addresses (Docker has no IPv6 by default).

## How to verify

Run from `deploy/`. The Docker run is the one that matters, because the app runs in a container:

    python3 check_db.py

    docker run --rm -v "$PWD":/w -w /w python:3.12-slim \
      sh -c 'pip install -q "psycopg[binary]" && python3 check_db.py'

Result after the fix (inside Docker): all 4 steps OK, PostgreSQL 17.12, user can
CREATE in schema `public`, no Flyway history yet (fresh database; Flyway creates
it on first start).

## Notes

- Do not commit `.env` (it holds the DB password).
- If this stops working later, first check that the Supabase project isn't paused,
  then re-copy the pooler host from the dashboard.
