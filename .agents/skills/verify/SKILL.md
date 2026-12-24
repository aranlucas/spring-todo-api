---
name: verify
description: Verify Spring Todo API by running the packaged jar on throwaway PostgreSQL and Redis containers, then attacking its migrations, login redirect, access rules and startup checks over HTTP. Use before shipping a change to endpoints, security, migrations, caching or configuration; skip for docs-only or test-only changes.
---

# Verify Spring Todo API

This runs the real jar the way the host does. Real sign-in needs the shared Sidequest account, and the issuer is fixed in code, so signed-in todo calls go through `httpTest` (step 5). Run everything from the repository root in one shell.

## Launch

Needs Docker, JDK 21, `jq`, and ports 4641 to 4643 free. The jar starts in a temporary directory so it cannot read a developer's `dev.properties`, and every setting is passed explicitly so an exported database URL cannot win. `app` replaces its shell so that `kill $APP` stops the jar itself: always call it with `&` or inside `( )`.

```sh
OUT=$(mktemp -d); echo "evidence: $OUT"
./gradlew -q bootJar && cp build/libs/spring-todo-api.jar "$OUT/app.jar"
docker run -d --rm --name todo-verify-pg -p 127.0.0.1:4642:5432 -e POSTGRES_PASSWORD=verify -e POSTGRES_DB=todos postgres:17-alpine
docker run -d --rm --name todo-verify-redis -p 127.0.0.1:4643:6379 redis:7-alpine
sql() { docker exec -i todo-verify-pg psql -h 127.0.0.1 -U postgres -d todos -v ON_ERROR_STOP=1 -At "$@"; }
for i in $(seq 30); do sql -c 'select 1' > /dev/null 2>&1 && break; sleep 1; done
app() { cd "$OUT" && exec env -i PATH="$PATH" HOME="$OUT" PORT=4641 REDIS_URL=redis://127.0.0.1:4643 \
  SPRING_DATASOURCE_URL=jdbc:postgresql://127.0.0.1:4642/todos SPRING_DATASOURCE_USERNAME=postgres SPRING_DATASOURCE_PASSWORD=verify \
  SIDEQUEST_CLIENT_ID=verify SIDEQUEST_CLIENT_SECRET=verify TODO_OWNER_SUBS=owner-sub "$@" "$JAVA" -jar app.jar; }
JAVA=$(/usr/libexec/java_home -v 21 2> /dev/null)/bin/java; [ -x "$JAVA" ] || JAVA=$(command -v java)
"$JAVA" -version 2>&1 | head -1
```

## Drive

1. Upgrade an old database. Seed a V1 table with a legacy row, then start the app. Expect versions `1 2 3` and the row kept, with no owner and `completed` false.

   ```sh
   sql < src/main/resources/db/migration/V1__create_todos.sql
   sql -c "insert into todos (id, content, email) values (1, 'Keep me', 'legacy@example.test')"
   app > "$OUT/app.log" 2>&1 & APP=$!
   curl -s --retry 40 --retry-delay 1 --retry-all-errors http://127.0.0.1:4641/actuator/health; echo
   kill -0 $APP || tail -30 "$OUT/app.log"
   sql -c 'select version from flyway_schema_history order by installed_rank' -c 'select id, content, owner_sub is null, completed from todos'
   ```

   Ready when health returns `"status":"UP"`; that includes the database and Redis. A migration change needs its own legacy row that would break it.

2. Signed-out access. Expect `302` for the read, `403` for POST, PATCH and DELETE (no CSRF token), `302` for `info`, and the row still there.

   ```sh
   code() { curl -s -o /dev/null -w '%{http_code}\n' "$@"; }
   T=http://127.0.0.1:4641
   code $T/todos; code -H 'content-type: application/json' -d '{"content":"x"}' $T/todos
   code -X PATCH -H 'content-type: application/json' -d '{"completed":true}' $T/todos/1; code -X DELETE $T/todos/1
   code $T/actuator/info; sql -c 'select count(*) from todos'
   ```

3. Login redirect behind a proxy. Expect the callback `https://todo.example.com/login/oauth2/code/sidequest`, `S256`, a `Secure; HttpOnly; SameSite=Lax` cookie, and a forged callback sent to `/login?error`.

   ```sh
   curl -s -D - -o /dev/null -H 'X-Forwarded-Proto: https' -H 'X-Forwarded-Host: todo.example.com' $T/oauth2/authorization/sidequest | grep -iE '^(location|set-cookie)'
   curl -s -o /dev/null -w '%{redirect_url}\n' "$T/login/oauth2/code/sidequest?code=x&state=forged"
   curl -s $T/v3/api-docs | jq -c '.paths | map_values(keys)'
   ```

4. Failure modes. Expect health `503 DOWN` while Redis is gone, `200` after it returns, and a refused start naming `TODO_OWNER_SUBS` when no owner is set.

   ```sh
   docker pause todo-verify-redis; curl -s -m 90 -w ' %{http_code}\n' $T/actuator/health
   docker unpause todo-verify-redis; code --retry 10 --retry-delay 1 $T/actuator/health
   kill $APP; wait $APP
   (app TODO_OWNER_SUBS=' , ') > "$OUT/refused.log" 2>&1; echo "exit $?"; grep -o 'TODO_OWNER_SUBS requires.*' "$OUT/refused.log" | head -1
   ```

5. Signed-in todos: `./gradlew httpTest` calls the controllers on real PostgreSQL and Redis with a test principal. If you changed one, add the case that would break it there: another owner's ID (404), blank or 256-character content (400), `{"completed":null}` (400), a repeated delete (404).

   ```sh
   ./gradlew httpTest
   ```

## Clean up

```sh
kill $APP 2>/dev/null; docker rm -f todo-verify-pg todo-verify-redis
lsof -nP -iTCP:4641 -sTCP:LISTEN   # expect nothing
```

## Report

Give each command and the output that proves the change, and quote `$OUT/app.log` if startup failed. State that live sign-in was not exercised.
