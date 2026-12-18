# deploy/

Tools to build the production `.env` for the CampusWari Docker stack.

## Files

| File | Role | In git? |
|---|---|---|
| `make_environment.py` | Asks questions, validates every answer, writes `.env` | yes |
| `default.toml` | Defaults, file locations, prompt order, which check each field gets. **No secrets.** | yes |
| `template/.env.example` | Shape of the output: keys, order, comments, `# [R]` required / `# [O]` optional | yes |
| `.env` | The result. Holds secrets (DB password, mail password, SILO keys, JWT private key) | **never** |
| `.env.partial`, `.env.bak` | Saved answers after Ctrl-C, and the previous `.env` | **never** |

## How it works

1. Run `python3 deploy/make_environment.py` (Python 3.11+). It writes `.env` into the **current directory**; use `--out DIR|FILE` to change that.
2. The project root is found with `git rev-parse --show-toplevel`. Relative paths in `default.toml` are relative to it.
3. Secret files are read from their locations (defaults in `default.toml`):
   - `secrets/ec-private.pem`, `secrets/ec-public.pem` -> stored in `.env` as `JWT_PRIVATE_KEY_B64` / `JWT_PUBLIC_KEY_B64`. The private key must be an unencrypted EC P-256 key (ES256) and match the public key.
   - `secrets/silo/silo_access_key.json` -> `MEDIA_S3_ENDPOINT`, `MEDIA_S3_ACCESS_KEY_ID`, `MEDIA_S3_SECRET_ACCESS_KEY`.
   Other files in `secrets/` are ignored.
4. Defaults for each prompt come from, in order: `.env.partial`, the existing `.env`, `default.toml`.
5. Each answer is validated when typed. A bad answer re-asks only that field (`!` keeps it anyway and lists it as an issue).
6. The finished file is checked against the template: required keys must have a value, and keys the template does not list are flagged.
7. `.env` is created with mode 600. Upload it to the host separately; it is never committed and never copied into the image.

`--yes` asks nothing, uses saved and default values, and refuses to write `.env` if anything is unresolved (so it only works once a `.env` with the secrets already exists).

## Changing behaviour without touching the script

- New default value or file location: edit `default.toml`.
- Different prompt order or a new field: edit `[[section]]` and `[field.KEY]` in `default.toml`, and add the key to `template/.env.example`.
- `default.toml` must never contain a password, key or token. The script refuses to run if it does.
