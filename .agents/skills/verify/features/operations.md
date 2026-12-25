# Health and startup

The host restarts the app when health is bad, and a wrong setting must stop a deploy instead of opening the app to everyone.

## Sub-features

- Health covers the database and Redis.
- Readiness does not.
- An empty owner list or a missing client stops startup.

## How to get to it (user POV)

Open `/actuator/health`.

## Driving it with curl and Docker

Preconditions: the helpers from [README.md](README.md).

1. Pause Redis. Expect `"status":"DOWN"` with `503`, and readiness still `200`. Then resume it and expect `200`.

   ```sh
   gate && dk pause "$REDIS"; web -m 90 -w ' %{http_code}\n' "$URL/actuator/health"; status_of "$URL/actuator/health/readiness"
   gate && dk unpause "$REDIS"; status_of --retry 20 --retry-delay 1 "$URL/actuator/health"
   ```

2. Close the database to new connections and end the open ones. Expect `503`, then `200` after it opens again.

   ```sh
   (DB=postgres; sql -c 'alter database todos allow_connections false' -c "select count(pg_terminate_backend(pid)) > 0 from pg_stat_activity where datname = 'todos'"); status_of -m 90 "$URL/actuator/health"
   (DB=postgres; sql -c 'alter database todos allow_connections true'); status_of --retry 20 --retry-delay 1 "$URL/actuator/health"
   ```

3. Pause the database, so that it is silent instead of closed. Expect `503` within about 20 seconds, twice, then `200` after it resumes.

   ```sh
   gate && dk pause "$PG"; for i in 1 2; do status_of -m 60 "$URL/actuator/health"; done
   gate && dk unpause "$PG"; status_of --retry 20 --retry-delay 1 "$URL/actuator/health"
   ```

4. Start a second jar without owners, then without a client secret. Expect `exit 1` twice, and the messages `TODO_OWNER_SUBS requires valid shared subjects` and `SIDEQUEST_CLIENT_SECRET is required`.

   ```sh
   refused TODO_OWNER_SUBS=' , '; grep -o 'TODO_OWNER_SUBS requires.*' "$EVIDENCE/refused.log" | head -1
   refused SIDEQUEST_CLIENT_SECRET=; grep -o 'SIDEQUEST_CLIENT_SECRET is.*' "$EVIDENCE/refused.log" | head -1
   ```

## Gotchas

- Health waits for a timeout while Redis or the database is away. An answer can take up to a minute for Redis, and about 20 seconds for the database.
