# SILO Access Scripts

Utilities for normalising and verifying SILO (MinIO) access-key files for CampusWari.

| File | Purpose |
| --- | --- |
| `normalise_silo_access_key.sh` | Converts a SILO credential JSON file into the format the app reads. |
| `test_silo_access.sh` | Checks a normalised key file end to end. |
| `template/silo_accesskey.json` | Schema reference for the input (`credentialFormat`) and output (`siloAccessFormat`), including default values. |

## Requirements

- Bash and `jq` (`sudo apt install jq`)
- For testing only: `curl` 7.75.0 or later (for `--aws-sigv4`) and GNU `grep` (for `-P`)

## Quick start

Run these from the project root. Save the credential file downloaded from the SILO console as `secrets/silo/credentials.json`, then:

```bash
./scripts/normalise_silo_access_key.sh secrets/silo/credentials.json
./scripts/test_silo_access.sh
```

The first command writes `secrets/silo/credentials.normalised.json`, which the second reads by default.

## Normalise a key file

```bash
./scripts/normalise_silo_access_key.sh INPUT_FILE [OPTIONS]
```

The input needs `url` (or `siloUrl`), `accessKey` and `secretKey`. Each must be a non-empty string that does not start with `<` (an unfilled placeholder). `api`, `path` and `anonymousPrefix` are optional.

| Option | Description |
| --- | --- |
| `--out PATH` | Output path. Default: `<name>.normalised.json` beside the input. |
| `--force` | Overwrite an existing output file. |
| `--anonymous-prefix PREFIX` | Set `anonymousPrefix` (alias: `--prefix`). |
| `-h`, `--help` | Show usage. |

`anonymousPrefix` comes from the option if given, otherwise from the input file, otherwise from the template. `api` and `path` come from the input file or the template, falling back to `s3v4` and `auto`.

Write to a specific path, replacing any existing file:

```bash
./scripts/normalise_silo_access_key.sh secrets/silo/credentials.json \
  --anonymous-prefix public/ \
  --out secrets/silo/silo_acess.json --force
```

## Test a normalised key

```bash
./scripts/test_silo_access.sh [KEY_FILE] [OPTIONS]
```

`KEY_FILE` defaults to `secrets/silo/credentials.normalised.json` in the project root. `anonymousPrefix` must not be empty; end it with `/` (for example `public/`).

| Option | Default |
| --- | --- |
| `--bucket NAME` | `campuswaripublic` |
| `--private-bucket NAME` | `campuswariprivate` |
| `--region REGION` | `us-east-1` |
| `-h`, `--help` | Show usage. |

The test uploads a temporary object to the live bucket and checks that:

1. Authenticated bucket listing works and includes the public bucket.
2. The object can be uploaded under `anonymousPrefix`.
3. An anonymous `GET` of it returns `200` with matching content.
4. An anonymous `GET` outside the prefix returns `403`.
5. An anonymous `GET` in the private bucket returns `403` (skipped if the bucket is not listed).
6. The object can be deleted.

If a check fails after the upload, the script still attempts to delete the object.

## Security

Key files contain a secret key, so do not commit them. The normaliser writes its output with mode `600` and leaves the input file unchanged; restrict or delete the downloaded original yourself.
