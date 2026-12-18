#!/usr/bin/env python3
"""Creates the .env file for the CampusWari Docker stack, in the CURRENT directory.

Run:  python3 make_environment.py                (interactive, writes ./.env)
      python3 make_environment.py --yes          (no questions: use saved/default values)
      python3 make_environment.py --out DIR|FILE (write somewhere else)

This is a one-time user tool. Docker never runs or copies it.

Three files drive it (all editable without touching this script):
  * default.toml  (next to this script)  file locations, prompt defaults, prompt order,
                                         which check each field gets. No secrets allowed in it.
  * template/.env.example                the shape of the output: which keys exist, their order,
                                         which are required ("# [R]") or optional ("# [O]").
  * the secret files default.toml points to (JWT PEM keys, SILO key JSON), found from the
    git top level (git rev-parse --show-toplevel).

You give the LOCATION of each secret file; the script reads it and writes the values
into .env, so .env is self-contained (you can upload it to your host on its own):
  * JWT private and public key (PEM)   -> JWT_PRIVATE_KEY_B64 / JWT_PUBLIC_KEY_B64 (base64, one line)
  * SILO key file (siloUrl, accessKey, secretKey)
                                       -> MEDIA_S3_ENDPOINT, MEDIA_S3_ACCESS_KEY_ID, MEDIA_S3_SECRET_ACCESS_KEY
                                          and a default for MEDIA_PUBLIC_BASE_URL (siloUrl/<public bucket>)
  * Anonymous-prefix policy (JSON, optional) -> the bucket and prefix named in its Resource ARNs
docker-entrypoint.sh decodes the JWT keys at start. If .env has none, it uses ./secrets or
generates a pair there (only if missing, never overwriting).

Behaviour
  * Every answer is checked as you type it. A bad answer re-asks ONLY that field.
    Type ! at that prompt to keep the value anyway (it is listed as an issue at the end).
  * For file locations, type - to skip: nothing is read and whatever is already in .env is kept.
  * Defaults come from, in order: .env.partial (interrupted run), the existing .env,
    default.toml. Re-running never means retyping.
  * The finished .env is checked against the template (required keys present, no unknown keys).
  * Ctrl-C saves your answers so far to .env.partial (mode 600).
  * An existing .env is copied to .env.bak before being replaced.

.env contains the JWT private key. Never commit it, never copy it into the image.
"""
from __future__ import annotations

import argparse
import base64
import getpass
import ipaddress
import json
import os
import re
import shutil
import subprocess
import sys
from datetime import datetime
from pathlib import Path
from urllib.parse import urlparse

try:
    import tomllib
except ModuleNotFoundError:                      # Python < 3.11
    sys.exit("make_environment.py needs Python 3.11 or newer (for tomllib).")

# The variable the app should read for the anonymous prefix. NOT verified against the app's
# configuration yet: change this one line if the app uses another name.
PREFIX_ENV = "MEDIA_PUBLIC_PREFIX"

SCRIPT_DIR = Path(__file__).resolve().parent
CONFIG_FILE = SCRIPT_DIR / "default.toml"


def _find_root() -> Path:
    """Project root = git top level (git rev-parse --show-toplevel); falls back to a folder with secrets/ or pom.xml."""
    if shutil.which("git"):
        try:
            r = subprocess.run(["git", "-C", str(SCRIPT_DIR), "rev-parse", "--show-toplevel"],
                               capture_output=True, text=True, timeout=10)
            if r.returncode == 0 and r.stdout.strip():
                return Path(r.stdout.strip())
        except (OSError, subprocess.SubprocessError):
            pass
    for cand in (SCRIPT_DIR, SCRIPT_DIR.parent):
        if (cand / "secrets").is_dir() or (cand / "pom.xml").is_file():
            return cand
    return SCRIPT_DIR


ROOT = _find_root()

# Output goes to the directory you run the script from (override with --out).
OUT = Path.cwd() / ".env"
PARTIAL = OUT.with_name(OUT.name + ".partial")
BACKUP = OUT.with_name(OUT.name + ".bak")

# Values filled from the files you point to (kept from an existing .env when you skip the file).
DERIVED = (
    "JWT_PRIVATE_KEY_B64", "JWT_PUBLIC_KEY_B64",
    "MEDIA_S3_ENDPOINT", "MEDIA_S3_ACCESS_KEY_ID", "MEDIA_S3_SECRET_ACCESS_KEY",
    PREFIX_ENV,
)
# Never allowed as a default in default.toml (it is committed to git).
NEVER_IN_DEFAULTS = {"DB_PASSWORD", "SENDER_APP_PASSWORD", *DERIVED}

PLACEHOLDER = re.compile(r"^(change-me.*|<set-me.*|you@gmail\.com)$")

# Filled by load_config().
CONFIG: dict = {}
PATHS: dict[str, str] = {}
FIELDS: dict[str, dict] = {}
SECTIONS: list[dict] = []
FIXED: dict[str, str] = {}
SECRET_KEYS: set[str] = set()


# ---------------------------------------------------------------- config (default.toml)
def load_config() -> None:
    global CONFIG, PATHS, FIELDS, SECTIONS, FIXED, SECRET_KEYS
    if not CONFIG_FILE.is_file():
        sys.exit(f"ERROR: {CONFIG_FILE} not found. It must sit next to make_environment.py.")
    raw = CONFIG_FILE.read_text(encoding="utf-8")
    if re.search(r"-----BEGIN [A-Z ]*PRIVATE KEY-----", raw):
        sys.exit(f"ERROR: {CONFIG_FILE.name} contains a private key. It is committed to git: remove it.")
    try:
        CONFIG = tomllib.loads(raw)
    except tomllib.TOMLDecodeError as exc:
        sys.exit(f"ERROR: {CONFIG_FILE.name} is not valid TOML: {exc}")

    PATHS = {k: str(v) for k, v in CONFIG.get("paths", {}).items()}
    FIXED = {k: str(v) for k, v in CONFIG.get("fixed", {}).items()}
    FIELDS = CONFIG.get("field", {})
    SECTIONS = CONFIG.get("section", [])
    problems: list[str] = []
    if not FIELDS or not SECTIONS:
        problems.append("needs [field.*] tables and at least one [[section]].")
    for key, cfg in FIELDS.items():
        name = cfg.get("check")
        if name not in CHECKS and name != "equals" and name != "bucket":
            problems.append(f"field {key}: unknown check '{name}'. Known: {', '.join(sorted(CHECKS))}, equals, bucket.")
        if name == "equals" and "value" not in cfg:
            problems.append(f"field {key}: check 'equals' needs a 'value'.")
        if cfg.get("secret"):
            SECRET_KEYS.add(key)
        if (cfg.get("secret") or key in NEVER_IN_DEFAULTS) and cfg.get("default"):
            problems.append(f"field {key}: a secret must not have a default in {CONFIG_FILE.name}.")
        if "regex" in cfg:
            try:
                re.compile(cfg["regex"])
            except re.error as exc:
                problems.append(f"field {key}: bad regex: {exc}")
    for sec in SECTIONS:
        for key in sec.get("fields", []):
            if key not in FIELDS:
                problems.append(f"section '{sec.get('title')}': field {key} has no [field.{key}] table.")
    for need in ("jwt_private_key", "jwt_public_key", "silo_key_file", "template"):
        if need not in PATHS:
            problems.append(f"[paths] is missing '{need}'.")
    if problems:
        sys.exit(f"ERROR in {CONFIG_FILE.name}:\n  - " + "\n  - ".join(problems))


def field_defaults() -> dict[str, str]:
    return {k: str(c.get("default", "")) for k, c in FIELDS.items() if not c.get("secret")}


# ---------------------------------------------------------------- env files
def parse_env(path: Path) -> dict[str, str]:
    values: dict[str, str] = {}
    if not path.is_file():
        return values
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


def quote(v: str) -> str:
    """Quote for docker compose env_file so $ and # survive."""
    if "'" not in v:
        return f"'{v}'"
    esc = v.replace("\\", "\\\\").replace('"', '\\"').replace("$", "$$")
    return f'"{esc}"'


SAFE_RAW = re.compile(r"^[A-Za-z0-9_.,:/@+=-]+$")


def fmt(v: str) -> str:
    return v if SAFE_RAW.match(v) else quote(v)


def write_private(path: Path, text: str) -> None:
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w", encoding="utf-8") as fh:
        fh.write(text)
    os.chmod(path, 0o600)


def load_defaults() -> tuple[dict[str, str], list[str]]:
    defaults = field_defaults()
    used = [CONFIG_FILE.name]
    for src in (OUT, PARTIAL):                   # lowest priority first
        parsed = parse_env(src)
        if not parsed:
            continue
        used.append(src.name)
        for k, v in parsed.items():
            if (k in FIELDS or k in DERIVED) and v and not PLACEHOLDER.match(v):
                defaults[k] = v
    return defaults, used


def resolve(p: str) -> Path:
    """Relative paths are tried against the git top level first, then the current directory."""
    path = Path(p).expanduser()
    if path.is_absolute():
        return path
    for base in (ROOT, Path.cwd(), SCRIPT_DIR):
        if (base / path).exists():
            return base / path
    return ROOT / path


def first_existing(rels: list[str]) -> str:
    for r in rels:
        if r and resolve(r).is_file():
            return r
    return ""


# ---------------------------------------------------------------- template
def parse_template(path: Path) -> list[tuple]:
    """Items: ("text", line) or ("key", NAME, required, dummy_value). The leading comment block is skipped."""
    if not path.is_file():
        sys.exit(f"ERROR: template {path} not found (set [paths] template in {CONFIG_FILE.name}).")
    lines = path.read_text(encoding="utf-8").splitlines()
    i = 0
    while i < len(lines) and lines[i].startswith("#"):
        i += 1
    while i < len(lines) and not lines[i].strip():
        i += 1
    items: list[tuple] = []
    prev = ""
    for line in lines[i:]:
        m = re.match(r"^([A-Z][A-Z0-9_]*)=(.*)$", line)
        if m:
            items.append(("key", m.group(1), prev.startswith("# [R]"), m.group(2)))
            prev = ""
        else:
            items.append(("text", line))
            prev = line
    return items


# ---------------------------------------------------------------- per-field checks
URL_CREDS = re.compile(r"^(jdbc:postgresql://)([^:/@]+):([^@]+)@(.*)$")
extracted: dict[str, str] = {}


def norm_plain(v: str) -> str:
    return v.strip()


def norm_db_url(v: str) -> str:
    v = v.strip()
    m = URL_CREDS.match(v)
    if m:
        extracted["DB_USER"], extracted["DB_PASSWORD"] = m.group(2), m.group(3)
        v = m.group(1) + m.group(4)
    if ("supabase.co" in v or "supabase.com" in v) and "sslmode=" not in v:
        v += ("&" if "?" in v else "?") + "sslmode=require"
    return v


def norm_no_spaces(v: str) -> str:
    return v.replace(" ", "").strip()


def norm_list(v: str) -> str:
    return ",".join(x.strip() for x in v.split(",") if x.strip())


def norm_domains(v: str) -> str:
    return ",".join(x.strip().lower() for x in v.split(",") if x.strip())


def norm_url(v: str) -> str:
    return v.strip().rstrip("/")


Result = tuple["str | None", "list[str]"]


DB_URL_RE = re.compile(r"^jdbc:postgresql://([^/:?#\s]+)(?::(\d+))?/([^/?#\s]+)(\?\S*)?$")
BUCKET_RE = re.compile(r"^[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]$")
DOMAIN_RE = re.compile(r"^(?=.{4,253}$)([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$")
LOCAL_HOSTS = ("localhost", "127.0.0.1", "::1", "[::1]")


def split_list(v: str) -> list[str]:
    return [x.strip() for x in v.split(",") if x.strip()]


def check_db_url(v: str, vals: dict[str, str]) -> Result:
    if not v.startswith("jdbc:postgresql://"):
        return "DB_URL must start with jdbc:postgresql://", []
    m = DB_URL_RE.match(v)
    if not m:
        return "Expected jdbc:postgresql://<host>[:port]/<database>[?options] (no spaces).", []
    host, port, _db, _opts = m.groups()
    if port and not 1 <= int(port) <= 65535:
        return f"Port {port} is out of range (1-65535).", []
    warns = []
    if host.lower() in LOCAL_HOSTS:
        warns.append("localhost inside a Docker container is the container itself, not your machine. "
                     "Use the host's IP or host.docker.internal if Postgres runs on the host.")
    if re.search(r"//db\.[a-z0-9]+\.supabase\.co", v):
        warns.append(
            "That is Supabase's direct host (IPv6 only, often unreachable from a plain Debian box). "
            "Better: Supabase > Connect > Session pooler, "
            "jdbc:postgresql://aws-0-<region>.pooler.supabase.com:5432/postgres?sslmode=require "
            "with user postgres.<project-ref>."
        )
    return None, warns


def check_db_user(v: str, vals: dict[str, str]) -> Result:
    if not v:
        return "DB_USER is empty.", []
    if re.search(r"\s", v):
        return "DB_USER must not contain spaces.", []
    if "pooler.supabase.com" in vals.get("DB_URL", "") and not v.startswith("postgres."):
        return None, [f"The Supabase pooler expects a user like postgres.<project-ref>, not '{v}'."]
    return None, []


def check_db_password(v: str, vals: dict[str, str]) -> Result:
    if not v:
        return "DB_PASSWORD is empty.", []
    warns = []
    if len(v) < 12:
        warns.append(f"Only {len(v)} characters; a production database password should be longer.")
    if v == vals.get("DB_USER"):
        warns.append("Password equals the user name.")
    return None, warns


def non_empty(name: str):
    def check(v: str, vals: dict[str, str]) -> Result:
        return (None if v else f"{name} is empty."), []
    return check


def check_cors(v: str, vals: dict[str, str]) -> Result:
    origins = split_list(v)
    if not origins:
        return "Give at least one origin.", []
    seen: set[str] = set()
    for o in origins:
        u = urlparse(o)
        if u.scheme != "https":
            return f"'{o}' must start with https:// (prod refuses http).", []
        if not u.hostname or u.path not in ("", "/") or u.query or u.fragment or u.username:
            return f"'{o}' must be an exact origin: https://host[:port], no path, no wildcard.", []
        if o.endswith("/"):
            return f"'{o}' must not end with a slash.", []
        if "*" in o:
            return f"'{o}': wildcards are not allowed.", []
        if re.match(r"^(localhost|127\.|::1)", u.hostname):
            return f"'{o}' is a local address; prod accepts only public https origins.", []
        if o in seen:
            return f"'{o}' is listed twice.", []
        seen.add(o)
    return None, []


def check_frontend(v: str, vals: dict[str, str]) -> Result:
    if not v.startswith("https://"):
        return "FRONTEND_BASE_URL must start with https://", []
    u = urlparse(v)
    if not u.hostname or u.query or u.fragment:
        return "FRONTEND_BASE_URL must be a plain address like https://www.example.com", []
    if re.match(r"^(localhost|127\.)", u.hostname):
        return "FRONTEND_BASE_URL is a local address; links in emails would not work.", []
    origin = f"{u.scheme}://{u.netloc}"
    if origin not in split_list(vals.get("CORS_ALLOWED_ORIGINS", "")):
        return None, [f"{origin} is not in CORS_ALLOWED_ORIGINS; the frontend would be blocked by CORS."]
    return None, []


def check_proxies(v: str, vals: dict[str, str]) -> Result:
    warns = []
    for item in split_list(v):
        try:
            net = ipaddress.ip_network(item, strict=False)
        except ValueError:
            return f"'{item}' is not an IP address or CIDR range.", []
        if net.prefixlen == 0:
            return f"'{item}' would trust X-Forwarded-For from everyone; that defeats the abuse protection.", []
        if net.prefixlen < 8 and net.version == 4:
            warns.append(f"'{item}' is a very wide range; list only your own proxies.")
    return None, warns


def check_email(v: str, vals: dict[str, str]) -> Result:
    return (None if re.match(r"^[^@\s]+@[^@\s]+\.[^@\s]+$", v) else "Not a valid email address."), []


def check_domains(v: str, vals: dict[str, str]) -> Result:
    domains = split_list(v)
    if not domains:
        return "Give at least one domain.", []
    for d in domains:
        if "@" in d:
            return "Domains only, like college.edu.in, not full addresses.", []
        if not DOMAIN_RE.match(d):
            return f"'{d}' is not a valid domain name.", []
    warns = []
    if set(domains) & {"gmail.com", "yahoo.com", "outlook.com", "hotmail.com"}:
        warns.append("A public mail domain lets anyone with such an address sign up, not only your college.")
    return None, warns


def check_app_password(v: str, vals: dict[str, str]) -> Result:
    if not v:
        return "Gmail app password is empty.", []
    if not v.isalnum():
        return "A Gmail app password has only letters and digits.", []
    return None, ([] if len(v) == 16 else [f"Gmail app passwords are 16 characters; this one is {len(v)}."])


def check_equal(name: str, wanted: str, why: str):
    def check(v: str, vals: dict[str, str]) -> Result:
        return (None if v == wanted else f"{name} must be '{wanted}' in prod ({why})."), []
    return check


def check_region(v: str, vals: dict[str, str]) -> Result:
    if not re.match(r"^[a-z0-9-]{2,30}$", v):
        return "Region looks like us-east-1 or auto (lowercase letters, digits, dashes).", []
    return None, []


def check_bucket(name: str):
    def check(v: str, vals: dict[str, str]) -> Result:
        if not BUCKET_RE.match(v) or ".." in v:
            return f"{name} must be 3-63 characters: lowercase letters, digits, dots, dashes.", []
        other = vals.get("MEDIA_INCOMING_BUCKET") if name == "MEDIA_PUBLIC_BUCKET" else None
        if other and v == other:
            return "The public and the private (incoming) bucket must be different buckets.", []
        return None, []
    return check


def check_base_url(v: str, vals: dict[str, str]) -> Result:
    if not v:
        return "MEDIA_PUBLIC_BASE_URL is empty.", []
    u = urlparse(v)
    if u.scheme not in ("http", "https") or not u.hostname or u.query or u.fragment:
        return "Expected a full address like https://media.example.edu (or https://host/bucket).", []
    if not v.startswith("https://"):
        return None, ["Not https: browsers block http images on an https site, and prod may refuse it."]
    return None, []



# ---------------------------------------------------------------- field registry (names used by "check =" in default.toml)
CHECKS = {
    "db_url": (norm_db_url, check_db_url),
    "db_user": (norm_plain, check_db_user),
    "db_password": (norm_plain, check_db_password),
    "cors": (norm_list, check_cors),
    "frontend_url": (norm_url, check_frontend),
    "proxies": (norm_list, check_proxies),
    "domains": (norm_domains, check_domains),
    "email": (norm_plain, check_email),
    "app_password": (norm_no_spaces, check_app_password),
    "region": (norm_plain, check_region),
    "base_url": (norm_url, check_base_url),
}


def build_field(key: str):
    """(label, normalise, check) for a field, from its [field.KEY] table in default.toml."""
    cfg = FIELDS[key]
    name = cfg["check"]
    if name == "equals":
        norm, base = norm_plain, check_equal(key, str(cfg["value"]), str(cfg.get("why", "fixed for prod")))
    elif name == "bucket":
        norm, base = norm_plain, check_bucket(key)
    else:
        norm, base = CHECKS[name]
    required = bool(cfg.get("required"))
    regex = cfg.get("regex")

    def check(v: str, vals: dict[str, str]) -> Result:
        if required and not v:
            return f"{key} is required.", []
        if v and regex and not re.fullmatch(regex, v):
            return cfg.get("regex_message", f"{key} does not match the expected format ({regex})."), []
        return base(v, vals)

    return cfg.get("label", key), norm, check


# ---------------------------------------------------------------- prompting
def read(prompt: str, secret: bool = False) -> str:
    if secret and sys.stdin.isatty():
        return getpass.getpass(prompt)
    return input(prompt)


def ask_field(key: str, vals: dict[str, str], defaults: dict[str, str], assume_yes: bool, unresolved: list[str]) -> str:
    label, norm, check = build_field(key)
    default = defaults.get(key, "")
    secret = key in SECRET_KEYS
    if assume_yes:
        value = norm(default)
        err, warns = check(value, vals)
        for w in warns:
            print(f"WARN:  {key}: {w}")
        if err:
            print(f"ERROR: {key}: {err}", file=sys.stderr)
            unresolved.append(f"{key}: {err}")
        return value

    if secret:
        prompt = f"{label}{' [Enter keeps the current one]' if default else ''}: "
    else:
        prompt = f"{label} [{default}]: "

    raw = read(prompt, secret)
    while True:
        value = norm(raw if raw != "" else default)
        err, warns = check(value, vals)
        for w in warns:
            print(f"WARN:  {w}")
        if not err:
            return value
        print(f"ERROR: {err}")
        again = read(f"  Fix {key} (or type ! to keep it anyway): ", secret)
        if again == "!":
            unresolved.append(f"{key}: {err}")
            return value
        raw = again if again != "" else raw


def ask_file(label: str, default_rel: str, loader, assume_yes: bool, unresolved: list[str], what: str, configured: str = ""):
    """Ask for a file location and load it. Returns (result, path) or (None, None) when skipped."""
    if assume_yes:
        if not default_rel:
            if configured:
                print(f"NOTE:  {what}: {configured} not found, skipped.")
            return None, None
        try:
            path = resolve(default_rel)
            return loader(path), path
        except ValueError as exc:
            print(f"WARN:  {what}: {exc}")
            unresolved.append(f"{what}: {exc}")
            return None, None
    hint = f"[{default_rel}]" if default_rel else (f"[none found; default.toml says {configured}]" if configured else "[none found]")
    while True:
        raw = read(f"{label} {hint} (- = skip and keep what .env has): ").strip()
        chosen = raw or default_rel
        if chosen in ("", "-"):
            return None, None
        path = resolve(chosen)
        try:
            return loader(path), path
        except ValueError as exc:
            print(f"ERROR: {exc}")


# ---------------------------------------------------------------- file loaders
def es256_problem(priv_pem: str) -> str | None:
    """The app signs with ES256, so the key must be an unencrypted EC key on curve P-256 (needs openssl)."""
    if not shutil.which("openssl"):
        return None
    try:
        r = subprocess.run(["openssl", "pkey", "-noout", "-text", "-passin", "pass:"],
                           input=priv_pem, capture_output=True, text=True, timeout=10)
    except (OSError, subprocess.SubprocessError):
        return None
    if r.returncode != 0:
        return "openssl cannot read this key (passphrase-protected, damaged, or not a private key)."
    if "prime256v1" not in r.stdout and "P-256" not in r.stdout:
        return "not an EC P-256 key; the app uses ES256 (generate with generate-keys.sh)."
    return None


def load_pem(kind: str):
    def loader(path: Path) -> str:
        if not path.is_file():
            raise ValueError(f"{path} does not exist.")
        text = path.read_text(encoding="utf-8", errors="replace")
        if "-----BEGIN" not in text or "-----END" not in text:
            raise ValueError(f"{path} is not a PEM file (no -----BEGIN / -----END lines).")
        if kind == "private" and "PRIVATE KEY" not in text:
            raise ValueError(f"{path} does not look like a private key (expected BEGIN ... PRIVATE KEY).")
        if kind == "private":
            problem = es256_problem(text)
            if problem:
                raise ValueError(f"{path}: {problem}")
        if kind == "public" and "PUBLIC KEY" not in text:
            raise ValueError(f"{path} does not look like a public key (expected BEGIN PUBLIC KEY).")
        return text if text.endswith("\n") else text + "\n"
    return loader


def pair_problem(priv_pem: str, pub_pem: str) -> str | None:
    """Uses openssl, when installed, to check the public key belongs to the private key."""
    if not shutil.which("openssl"):
        return None
    try:
        r = subprocess.run(["openssl", "pkey", "-pubout"], input=priv_pem, capture_output=True, text=True, timeout=10)
    except (OSError, subprocess.SubprocessError):
        return None
    if r.returncode != 0:
        return "openssl could not read the private key."
    if "".join(r.stdout.split()) != "".join(pub_pem.split()):
        return "The public key does not belong to this private key."
    return None


def load_silo(path: Path) -> dict[str, str]:
    if not path.is_file():
        raise ValueError(f"{path} does not exist.")
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
    except json.JSONDecodeError as exc:
        raise ValueError(f"{path} is not valid JSON: {exc}")
    if not isinstance(data, dict):
        raise ValueError(f"{path} must contain a JSON object.")
    for f in ("siloUrl", "accessKey", "secretKey"):
        if not isinstance(data.get(f), str) or not data[f].strip():
            raise ValueError(f"{path} is missing the '{f}' field.")
    if not re.match(r"^https?://", data["siloUrl"].strip()):
        raise ValueError("siloUrl must start with http:// or https://")
    return {"siloUrl": data["siloUrl"].strip().rstrip("/"), "accessKey": data["accessKey"].strip(), "secretKey": data["secretKey"].strip()}


ARN = re.compile(r"^arn:aws:s3:::([^/]+)/(.+?)/\*$")


def load_policy(path: Path) -> dict:
    if not path.is_file():
        raise ValueError(f"{path} does not exist.")
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
    except json.JSONDecodeError as exc:
        raise ValueError(f"{path} is not valid JSON: {exc}")
    statements = data.get("Statement", []) if isinstance(data, dict) else []
    if isinstance(statements, dict):
        statements = [statements]
    found: set[tuple[str, str]] = set()
    actions: set[str] = set()
    for st in statements:
        if not isinstance(st, dict) or st.get("Effect") != "Allow":
            continue
        resources = st.get("Resource", [])
        resources = [resources] if isinstance(resources, str) else resources
        acts = st.get("Action", [])
        acts = [acts] if isinstance(acts, str) else acts
        for r in resources:
            m = ARN.match(r)
            if m:
                found.add((m.group(1), m.group(2)))
                actions.update(acts)
    if not found:
        raise ValueError("no Resource like arn:aws:s3:::<bucket>/<prefix>/* in an Allow statement.")
    if len(found) > 1:
        raise ValueError("more than one bucket/prefix in the policy: " + ", ".join(f"{b}/{p}" for b, p in sorted(found)))
    bucket, prefix = next(iter(found))
    return {"bucket": bucket, "prefix": prefix, "actions": sorted(actions)}


# ---------------------------------------------------------------- steps
def step_jwt(vals, defaults, assume_yes, unresolved, sources) -> None:
    print("\n== JWT signing keys (read from the files you name, stored in .env as base64) ==")
    priv_conf, pub_conf = PATHS["jwt_private_key"], PATHS["jwt_public_key"]
    priv_default, pub_default = first_existing([priv_conf]), first_existing([pub_conf])
    priv = pub = None
    while True:
        priv, priv_path = ask_file("JWT private key file", priv_default, load_pem("private"), assume_yes, unresolved, "JWT private key", priv_conf)
        pub, pub_path = ask_file("JWT public key file ", pub_default, load_pem("public"), assume_yes, unresolved, "JWT public key", pub_conf)
        if priv is None or pub is None:
            break
        problem = pair_problem(priv, pub)
        if not problem:
            break
        print(f"ERROR: {problem}")
        if assume_yes:
            unresolved.append(f"JWT keys: {problem}")
            break
        if read("  Enter to choose the files again, or ! to keep them anyway: ").strip() == "!":
            unresolved.append(f"JWT keys: {problem}")
            break
    if priv is not None and pub is not None:
        vals["JWT_PRIVATE_KEY_B64"] = base64.b64encode(priv.encode()).decode()
        vals["JWT_PUBLIC_KEY_B64"] = base64.b64encode(pub.encode()).decode()
        sources["JWT keys"] = f"{priv_path} + {pub_path}"
    elif priv is not None or pub is not None:
        print("WARN:  only one JWT key file was read; both are needed, so neither is stored.")
        unresolved.append("JWT keys: only one of the two files was given.")


def step_silo(vals, defaults, assume_yes, unresolved, sources) -> None:
    print("\n== SILO access (read from the key file, stored in .env) ==")
    conf = PATHS["silo_key_file"]
    data, path = ask_file("SILO key file (JSON)", first_existing([conf]), load_silo, assume_yes, unresolved, "SILO key file", conf)
    if data is None:
        return
    vals["MEDIA_S3_ENDPOINT"] = data["siloUrl"]
    vals["MEDIA_S3_ACCESS_KEY_ID"] = data["accessKey"]
    vals["MEDIA_S3_SECRET_ACCESS_KEY"] = data["secretKey"]
    bucket = vals.get("MEDIA_PUBLIC_BUCKET") or "campuswaripublic"
    defaults["MEDIA_PUBLIC_BASE_URL"] = f"{data['siloUrl']}/{bucket}"
    sources["SILO access"] = str(path)
    if not data["siloUrl"].startswith("https://"):
        print(f"WARN:  siloUrl is {data['siloUrl']} (not https). Fine for a local SILO or the dummy key, not for production.")


def step_policy(vals, defaults, assume_yes, unresolved, sources) -> None:
    conf = PATHS.get("anonymous_policy", "")
    if not conf:
        return                                   # not configured: nothing to ask
    print("\n== Anonymous-access prefix (read from the policy JSON) ==")
    info, path = ask_file("Anonymous prefix policy (JSON)", first_existing([conf]), load_policy, assume_yes, unresolved, "Anonymous prefix policy", conf)
    if info is None:
        return
    vals[PREFIX_ENV] = info["prefix"]
    sources["Public prefix"] = f"{path} ({info['bucket']}/{info['prefix']})"
    if info["bucket"] != vals.get("MEDIA_PUBLIC_BUCKET"):
        msg = f"The policy is for bucket '{info['bucket']}' but MEDIA_PUBLIC_BUCKET is '{vals.get('MEDIA_PUBLIC_BUCKET')}'."
        print(f"ERROR: {msg}")
        if not assume_yes and read(f"  Use '{info['bucket']}' as MEDIA_PUBLIC_BUCKET? [Y/n]: ").strip().lower() in ("", "y", "yes"):
            vals["MEDIA_PUBLIC_BUCKET"] = info["bucket"]
            if vals.get("MEDIA_S3_ENDPOINT") and defaults.get("MEDIA_PUBLIC_BASE_URL", "").startswith(vals["MEDIA_S3_ENDPOINT"]):
                defaults["MEDIA_PUBLIC_BASE_URL"] = f"{vals['MEDIA_S3_ENDPOINT']}/{info['bucket']}"
                print("NOTE:  MEDIA_PUBLIC_BASE_URL default updated to match; check it below.")
        else:
            unresolved.append(f"MEDIA_PUBLIC_BUCKET: {msg}")
    risky = [a for a in info["actions"] if a in ("s3:PutObject", "s3:DeleteObject", "s3:*")]
    if risky:
        print(f"WARN:  this policy lets ANYONE ({', '.join(risky)}) under '{info['prefix']}/'. "
              "Anonymous read is enough for public images; use this only if your host requires it.")


def save_partial(vals: dict[str, str]) -> None:
    write_private(PARTIAL, "\n".join(f"{k}={quote(v)}" for k, v in vals.items() if v) + "\n")


def render(vals: dict[str, str], tmpl: list[tuple]) -> tuple[str, list[str], list[str]]:
    """Fill the template with the values. Returns (text, required keys missing, keys the template lacks)."""
    v = {**FIXED, **{k: x for k, x in vals.items() if x}}
    out: list[str] = [
        f"# Generated by make_environment.py on {datetime.now().astimezone().isoformat(timespec='seconds')}.",
        "# Contains secrets, including the JWT private key. Do not commit. Do not put in the image.",
        "",
    ]
    known: set[str] = set()
    missing: list[str] = []
    for item in tmpl:
        if item[0] == "text":
            out.append(item[1])
            continue
        _, key, required, _dummy = item
        known.add(key)
        if v.get(key):
            out.append(f"{key}={fmt(v[key])}")
        else:
            out.append(f"# {key}=")
            if required:
                missing.append(key)
    extra = [k for k in v if k not in known]
    if extra:
        out += ["", "# Keys the template does not list (add them to the template or remove them here)"]
        out += [f"{k}={fmt(v[k])}" for k in extra]
    return "\n".join(out).rstrip("\n") + "\n", missing, extra


def not_gitignored(paths: list[Path]) -> list[Path]:
    if not shutil.which("git"):
        return []
    bad = []
    for p in paths:
        if not p.exists():
            continue
        try:
            r = subprocess.run(["git", "-C", str(OUT.parent), "check-ignore", "-q", str(p)], capture_output=True, timeout=10)
        except (OSError, subprocess.SubprocessError):
            continue
        if r.returncode == 1:          # 0 = ignored, 1 = not ignored, 128 = not a git repo
            bad.append(p)
    return bad


# ---------------------------------------------------------------- main
def main() -> int:
    ap = argparse.ArgumentParser(description="Create the .env file for the CampusWari Docker stack.")
    ap.add_argument("--yes", "-y", action="store_true", help="no questions; use saved/default values and default file locations")
    ap.add_argument("--out", metavar="DIR|FILE", help="where to write the env file (default: ./.env in the current directory)")
    args = ap.parse_args()

    global OUT, PARTIAL, BACKUP
    if args.out:
        target = Path(args.out).expanduser().resolve()
        OUT = target / ".env" if target.is_dir() else target
        PARTIAL = OUT.with_name(OUT.name + ".partial")
        BACKUP = OUT.with_name(OUT.name + ".bak")
    if not OUT.parent.is_dir():
        print(f"ERROR: directory {OUT.parent} does not exist.", file=sys.stderr)
        return 2

    load_config()
    tmpl = parse_template(resolve(PATHS["template"]))
    if "openapi" in FIXED.get("SPRING_PROFILES_ACTIVE", ""):
        sys.exit("ERROR: SPRING_PROFILES_ACTIVE in default.toml contains 'openapi'; prod refuses to start with it.")

    defaults, used = load_defaults()
    print(f"Creating {OUT}")
    print(f"Project root: {ROOT}")
    print("Defaults taken from: " + ", ".join(used))
    print("Enter keeps the [default]. A bad answer re-asks only that field; type ! to keep it anyway.")

    vals: dict[str, str] = {}
    unresolved: list[str] = []
    sources: dict[str, str] = {}
    late = [k for sec in SECTIONS for k in sec.get("fields", []) if FIELDS[k].get("after_files")]

    try:
        for sec in SECTIONS:
            print(f"\n== {sec.get('title', '')} ==")
            for key in sec.get("fields", []):
                if key in late:
                    continue
                vals[key] = ask_field(key, vals, defaults, args.yes, unresolved)
                if key == "DB_URL" and extracted:
                    defaults["DB_USER"], defaults["DB_PASSWORD"] = extracted["DB_USER"], extracted["DB_PASSWORD"]
                    print("NOTE:  credentials found inside DB_URL were moved to DB_USER and DB_PASSWORD "
                          "(just press Enter on the next two questions).")

        step_silo(vals, defaults, args.yes, unresolved, sources)
        step_policy(vals, defaults, args.yes, unresolved, sources)
        for key in late:
            vals[key] = ask_field(key, vals, defaults, args.yes, unresolved)
        step_jwt(vals, defaults, args.yes, unresolved, sources)
    except (KeyboardInterrupt, EOFError):
        print()
        if vals:
            save_partial(vals)
            print(f"Stopped. Your answers so far are saved in {PARTIAL}; run the script again to continue.")
        return 130

    # Whatever was skipped keeps its value from an existing .env.
    for key in DERIVED:
        if not vals.get(key) and defaults.get(key):
            vals[key] = defaults[key]
            sources.setdefault("Kept from existing .env", "")
            sources["Kept from existing .env"] += (", " if sources["Kept from existing .env"] else "") + key

    text, missing, extra = render(vals, tmpl)
    for k in missing:
        if not any(u.startswith(f"{k}:") for u in unresolved):      # not already reported by its own check
            unresolved.append(f"{k}: required by the template but has no value.")
    for k in extra:
        unresolved.append(f"{k}: not in the template (typo, or the template is out of date).")

    if args.yes and unresolved:
        print("\nNot writing .env (--yes and there are unresolved problems):", file=sys.stderr)
        for p in unresolved:
            print(f"  - {p}", file=sys.stderr)
        return 1

    if OUT.exists():
        shutil.copy2(OUT, BACKUP)
        os.chmod(BACKUP, 0o600)
    write_private(OUT, text)
    PARTIAL.unlink(missing_ok=True)

    print(f"\nWrote {OUT} (mode 600).")
    for what, src in sources.items():
        print(f"  {what:<26}{('<- ' + src) if src else ''}")
    if not vals.get("JWT_PRIVATE_KEY_B64"):
        print("  No JWT keys in .env: the container will use ./secrets or generate a pair there on first start.")
    if not vals.get("MEDIA_S3_ACCESS_KEY_ID"):
        print("  No SILO credentials in .env: the container falls back to the mounted SILO key file, if any.")
    if unresolved:
        print(f"\n{len(unresolved)} issue(s) you chose to keep:")
        for p in unresolved:
            print(f"  - {p}")
        print("The app (prod profile) may refuse to start until these are fixed. Re-run this script to change them.")
    bad = not_gitignored([OUT, PARTIAL, BACKUP])
    if bad:
        print("\nWARNING: git does not ignore: " + ", ".join(str(p) for p in bad)
              + "\n         They hold secrets (the JWT private key). Add them to .gitignore before any commit.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
