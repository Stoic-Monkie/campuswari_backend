#!/usr/bin/env python3
"""Tests the database connection using DB_URL, DB_USER and DB_PASSWORD from the .env file.

Run:  python3 check_db.py              (reads ./.env)
      python3 check_db.py path/to/.env

Steps, each reported on its own line:
  1. read and parse the settings           3. TCP connect to host:port
  2. DNS lookup of the host                4. real login and one harmless query
Step 4 needs a driver: `pip install "psycopg[binary]"` (preferred), or the `psql` command.
Without either, the script stops after step 3 and says so. The password is never printed.
Exit code 0 = all steps passed, 1 = a step failed, 2 = could not run a login check.

Notes:
  * All checks run over ONE connection (one login), not one per query.
  * Login timeout is 10 s and a timed-out login is retried once.
  * Warns when the host only has IPv6 addresses (Docker containers usually have no IPv6).
"""
from __future__ import annotations

import os
import re
import shutil
import socket
import subprocess
import sys
from pathlib import Path
from urllib.parse import parse_qsl

TCP_TIMEOUT = 5      # seconds for the plain TCP connect test
LOGIN_TIMEOUT = 10   # seconds for SSL + password handshake (distant servers are slow)
RETRIES = 1          # extra attempts after a timeout
SEP = "\x1f"         # column separator for psql output


def ok(msg: str) -> None:
    print(f"  OK    {msg}")


def warn(msg: str) -> None:
    print(f"  WARN  {msg}")


def fail(msg: str, hint: str = "") -> int:
    print(f"  FAIL  {msg}")
    if hint:
        print(f"        -> {hint}")
    return 1


def parse_env(path: Path) -> dict[str, str]:
    values: dict[str, str] = {}
    for line in path.read_text(encoding="utf-8", errors="replace").splitlines():
        m = re.match(r"^([A-Z][A-Z0-9_]*)=(.*)$", line)
        if not m:
            continue
        key, val = m.group(1), m.group(2).strip()
        if len(val) >= 2 and val[0] == val[-1] == "'":
            val = val[1:-1]
        elif len(val) >= 2 and val[0] == val[-1] == '"':
            val = val[1:-1].replace("$$", "$").replace('\\"', '"').replace("\\\\", "\\")
        values[key] = val
    return values


JDBC = re.compile(r"^jdbc:postgresql://(\[[0-9a-fA-F:]+\]|[^/:?#\s]+)(?::(\d+))?/([^/?#\s]+)(?:\?(\S*))?$")

# One statement, one row, so everything happens in a single connection.
# query_to_xml lets us count flyway rows only if the table exists (plain SQL would fail to parse otherwise).
SQL = """
select version(),
       current_user,
       current_database(),
       case when to_regclass('public.flyway_schema_history') is not null
            then (xpath('/row/c/text()',
                  query_to_xml('select count(*) as c from public.flyway_schema_history', false, true, '')))[1]::text
       end,
       has_schema_privilege(current_user, 'public', 'CREATE')
"""


def report(row: tuple) -> int:
    version, who, db, flyway_count, can_create = row
    ok("server: " + str(version).split(" on ")[0])
    ok(f"logged in as: {who} on database {db}")
    if flyway_count is None:
        ok("Flyway: no history table yet (fresh database; Flyway creates it on first start)")
    else:
        ok(f"Flyway: {flyway_count} migration(s) already applied")
    if can_create in (True, "t", "True", "true"):
        ok("user can create tables in schema public (Flyway needs this)")
    else:
        warn("user cannot CREATE in schema public; Flyway migrations will fail")
    return 0


def is_timeout(text: str) -> bool:
    t = text.lower()
    return "timeout" in t or "timed out" in t


def with_retry(attempt):
    """Run attempt() -> row. On a timeout, retry up to RETRIES times. Raises the last error."""
    for n in range(RETRIES + 1):
        try:
            return attempt()
        except Exception as exc:
            if n < RETRIES and is_timeout(str(exc)):
                warn(f"login timed out, retrying ({n + 1}/{RETRIES})...")
                continue
            raise


def main() -> int:
    env_path = Path(sys.argv[1] if len(sys.argv) > 1 else ".env")
    print(f"1. Settings from {env_path}")
    if not env_path.is_file():
        return fail(f"{env_path} not found", "run from the folder holding .env, or pass its path")
    env = parse_env(env_path)
    missing = [k for k in ("DB_URL", "DB_USER", "DB_PASSWORD") if not env.get(k)]
    if missing:
        return fail("missing in .env: " + ", ".join(missing))
    m = JDBC.match(env["DB_URL"])
    if not m:
        return fail("DB_URL is not jdbc:postgresql://host[:port]/database[?options]")
    host, port, dbname, query = m.group(1).strip("[]"), int(m.group(2) or 5432), m.group(3), m.group(4) or ""
    opts = dict(parse_qsl(query))
    user, password = env["DB_USER"], env["DB_PASSWORD"]
    sslmode = opts.get("sslmode") or ("require" if opts.get("ssl") == "true" else "prefer")
    ok(f"host={host} port={port} database={dbname} user={user} sslmode={sslmode}")
    if host in ("localhost", "127.0.0.1", "::1"):
        print("  NOTE  localhost here is this machine. Inside a Docker container it would be the container itself.")

    print("2. DNS lookup")
    try:
        addrs = sorted({a[4][0] for a in socket.getaddrinfo(host, port, type=socket.SOCK_STREAM)})
    except socket.gaierror as exc:
        return fail(f"cannot resolve {host}: {exc}", "check the host name and your network/DNS")
    ok(", ".join(addrs))
    if addrs and all(":" in a for a in addrs):
        warn("this host has ONLY IPv6 addresses. It works from this machine, but Docker containers")
        print("        usually have no IPv6, so the app would likely fail to connect from inside the container.")
        print("        Fix: use the Supabase Session pooler (IPv4) host, e.g. aws-0-<region>.pooler.supabase.com,")
        print("        with user postgres.<project-ref>; or enable IPv6 in Docker.")

    print(f"3. TCP connect (timeout {TCP_TIMEOUT}s)")
    last = None
    for fam, typ, proto, _c, sa in socket.getaddrinfo(host, port, type=socket.SOCK_STREAM):
        try:
            with socket.socket(fam, typ, proto) as s:
                s.settimeout(TCP_TIMEOUT)
                s.connect(sa)
            ok(f"connected to {sa[0]}:{port}")
            break
        except OSError as exc:
            last = exc
    else:
        return fail(f"cannot reach {host}:{port}: {last}",
                    "is Postgres running and listening on that address? firewall? for Supabase use the Session pooler (IPv4)")

    print(f"4. Login and query (one connection, timeout {LOGIN_TIMEOUT}s, {RETRIES} retry)")

    try:
        import psycopg                                    # type: ignore
    except ImportError:
        psycopg = None

    if psycopg:
        def attempt() -> tuple:
            with psycopg.connect(host=host, port=port, dbname=dbname, user=user, password=password,
                                 sslmode=sslmode, connect_timeout=LOGIN_TIMEOUT) as conn:
                with conn.cursor() as cur:
                    cur.execute(SQL)
                    return cur.fetchone()
        try:
            return report(with_retry(attempt))
        except Exception as exc:                          # driver errors vary; show the message only
            text = str(exc).strip()
            return fail(text.splitlines()[0] if text else repr(exc), login_hint(text))

    if shutil.which("psql"):
        cmd = ["psql", "-w", "-X", "-A", "-t", "-F", SEP, "-h", host, "-p", str(port),
               "-U", user, "-d", dbname, "-c", SQL]
        e = {**os.environ, "PGPASSWORD": password, "PGSSLMODE": sslmode, "PGCONNECT_TIMEOUT": str(LOGIN_TIMEOUT)}

        def attempt() -> tuple:
            try:
                r = subprocess.run(cmd, env=e, capture_output=True, text=True, timeout=LOGIN_TIMEOUT + 20)
            except subprocess.TimeoutExpired:
                raise RuntimeError("psql timed out")
            if r.returncode != 0:
                raise RuntimeError(r.stderr.strip() or "psql failed")
            parts = r.stdout.strip("\r\n").split(SEP)
            if len(parts) != 5:
                raise RuntimeError(f"unexpected psql output: {r.stdout.strip()[:200]!r}")
            return (parts[0], parts[1], parts[2], parts[3] or None, parts[4])
        try:
            return report(with_retry(attempt))
        except Exception as exc:
            text = str(exc).strip()
            return fail(text.splitlines()[0] if text else "psql failed", login_hint(text))

    print("  SKIP  no driver. Install one to test the login itself:")
    print('        pip install "psycopg[binary]"      (or install the psql client)')
    print("        Steps 1-3 passed, so the host is reachable; user/password/database are NOT verified.")
    return 2


def login_hint(text: str) -> str:
    t = text.lower()
    if "password authentication failed" in t:
        return "wrong DB_USER or DB_PASSWORD (Supabase pooler user is postgres.<project-ref>)"
    if "does not exist" in t and "database" in t:
        return "the database name in DB_URL does not exist; create it or fix the URL"
    if "ssl" in t:
        return "SSL mismatch: add ?sslmode=require to DB_URL (hosted DBs), or sslmode=disable for a plain local one"
    if "pg_hba" in t:
        return "server rejected this client address; check pg_hba.conf (local Postgres) or the allow-list"
    if "tenant or user not found" in t:
        return "Supabase pooler: the user must be postgres.<project-ref> and the region host must match"
    if is_timeout(t):
        return ("server did not answer in time; check firewall, the port, and your IPv6 route "
                "(for Supabase try the Session pooler, which has IPv4)")
    return ""


if __name__ == "__main__":
    sys.exit(main())
