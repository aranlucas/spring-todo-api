---
name: verify
description: Verify Spring Todo API by running the packaged jar on throwaway PostgreSQL and Redis containers, then attacking its migrations, login redirect, access rules and startup checks over HTTP. Use before shipping a change to endpoints, security, migrations, caching or configuration; skip for docs-only or test-only changes.
---

# Verify Spring Todo API

`./gradlew check` covers the suites. This runs the real jar the way the host does. No secrets are needed. Real sign-in needs the shared Sidequest account, and the issuer is fixed in code, so signed-in calls go through `httpTest`.

## Launch

Needs Docker, JDK 21, `curl`, `jq` and `lsof`. Run everything from the repository root in one zsh or bash shell. The run builds a copy of your working tree without ignored or `.env*` files, so it never reads `dev.properties`. It uses a temporary home and Gradle folder, two containers of its own and free ports, so two runs can go side by side. The first build downloads Gradle and all libraries.

```sh
REPO=$PWD EVIDENCE=${VERIFY_EVIDENCE:-$(mktemp -d)} RUN=$(mktemp -d) APP= PG= REDIS= URL= SUMS= DB= CHECKED=; COPY=$RUN/app JAR=$RUN/app/build/libs/spring-todo-api.jar
DOCKER=$(docker context inspect -f '{{.Endpoints.docker.Host}}'); JDK=$(/usr/libexec/java_home -v 21 2> /dev/null || java -XshowSettings:properties -version 2>&1 | sed -n 's/^ *java.home = //p')
iso() { env -i PATH="$JDK/bin:$PATH" JAVA_HOME="$JDK" HOME="${RUN:?}/home" TMPDIR="${TMPDIR:-/tmp}" "$@" < /dev/null; }
dk() { iso DOCKER_HOST="$DOCKER" DOCKER_CONFIG="$RUN/docker" docker "$@"; }
box() { dk run -d --label "verify=$RUN" "$@"; }
gradle() { (cd "$COPY" && iso DOCKER_HOST="$DOCKER" DOCKER_CONFIG="$RUN/docker" GRADLE_USER_HOME="$RUN/gradle" JAVA_TOOL_OPTIONS="-Duser.home=$RUN/home" ./gradlew --no-daemon "$@"); }
files() { comm -23 <(git --no-optional-locks -C "$REPO" ls-files -co --exclude-standard | sort -u) <(git --no-optional-locks -C "$REPO" ls-files -d | sort -u) | grep -vE '(^|/)\.env'; }
sums() { files | (cd "$REPO" && tr '\n' '\0' | xargs -0 shasum 2> /dev/null); }
db() { dk exec "$PG" psql -h 127.0.0.1 -U postgres -d "$DB" -v ON_ERROR_STOP=1 -At "$@"; }
track() { ps -ww -o pid=,lstart=,command= -p "$1" >> "$RUN/procs"; }
alive() { ps -ww -o pid=,lstart=,command= -p "$(awk '{print $1}' "$RUN/procs" | paste -sd, -)" 2> /dev/null | grep -Fxf "$RUN/procs" | awk '{print $1}'; }
listens() { iso lsof -nP -a -p "$APP" -iTCP -sTCP:LISTEN -Fn | sed -n 's/^n//p'; }
app() { cd "$RUN/work" && exec env -i PATH="$PATH" HOME="$RUN/home" SERVER_ADDRESS=127.0.0.1 PORT=0 REDIS_URL="redis://$(dk port "$REDIS" 6379/tcp)" \
  SPRING_DATASOURCE_URL="jdbc:postgresql://$(dk port "$PG" 5432/tcp)/$DB" SPRING_DATASOURCE_USERNAME=postgres SPRING_DATASOURCE_PASSWORD=verify \
  SIDEQUEST_CLIENT_ID=verify SIDEQUEST_CLIENT_SECRET=verify TODO_OWNER_SUBS=owner-sub "$@" "$JDK/bin/java" -Duser.home="$RUN/home" -Dhttps.proxyHost=127.0.0.1 -Dhttps.proxyPort=9 -jar "$JAR"; }
start() {
  local i; CHECKED=; DB=$1; app >> "$EVIDENCE/app.log" 2>&1 < /dev/null & APP=$!
  for i in $(seq 120); do kill -0 "$APP" 2> /dev/null || return 1; [ -n "$(listens)" ] && break; sleep 0.5; done
  track "$APP"; URL=http://$(listens); iso curl -s --retry 30 --retry-delay 1 --retry-all-errors "$URL/actuator/health"; echo
}
launch() {
  local i; [ -n "$RUN" ] && mkdir -p "$EVIDENCE" "$RUN/home" "$RUN/docker" "$RUN/work" "$RUN/gradle/init.d" "$COPY" && : > "$RUN/procs" || return 1
  SUMS=$(sums); files | tar -C "$REPO" -cf - -T - | tar -xf - -C "$COPY" || return 1
  echo "allprojects { tasks.withType(Test).configureEach { systemProperty 'user.home', '$RUN/home' } }" > "$RUN/gradle/init.d/home.gradle"
  gradle -q bootJar > "$EVIDENCE/build.log" 2>&1 || return 1
  PG=$(box -p 127.0.0.1::5432 -e POSTGRES_PASSWORD=verify -e POSTGRES_DB=todos postgres:17-alpine 2>> "$EVIDENCE/build.log") && REDIS=$(box -p 127.0.0.1::6379 redis:7-alpine 2>> "$EVIDENCE/build.log") || return 1
  DB=todos; for i in $(seq 60); do db -c 'select 1' > /dev/null 2>&1 && break; sleep 1; done
  db -q -c "$(cat "$COPY/src/main/resources/db/migration/V1__create_todos.sql")" -c "insert into todos (id, content, email) values (1, 'Keep me', 'legacy@example.test')" && start todos
}
launch; echo "launch $?"
```

`"status":"UP"` and `launch 0` mean something answers; Doctor proves that it is this app. The database starts at version 1 with one old todo, so this start also ran the later migrations. If it failed, read `build.log` and `app.log` in `$EVIDENCE`, clean up and stop. Clean up before you launch again.

## Doctor

```sh
gate() { [ -n "$RUN" ] && [ "$CHECKED" = "$RUN" ] || { echo "STOP: Doctor has not passed" >&2; return 1; }; }
is() { dk inspect -f '{{.State.Running}} {{index .Config.Labels "verify"}} {{range .NetworkSettings.Ports}}{{range .}}{{.HostIp}}{{end}}{{end}}' "$1"; }
checks() {
  [ "$(is "$PG")" = "true $RUN 127.0.0.1" ] && [ "$(is "$REDIS")" = "true $RUN 127.0.0.1" ] && echo "containers are ours" &&
    [ -n "$APP" ] && alive | grep -qx "$APP" && [ "http://$(listens)" = "$URL" ] && [ "${URL%:*}" = http://127.0.0.1 ] && echo "port is ours, on loopback only" &&
    [ -n "$SUMS" ] && [ "$SUMS" = "$(sums)" ] && echo "$SUMS" | (cd "$COPY" && shasum -c --status) && [ -z "$(find "$COPY/src" "$COPY/build.gradle" -newer "$JAR" -type f)" ] && iso lsof -a -p "$APP" "$JAR" > /dev/null && echo "build is current" &&
    "$JDK/bin/java" -version 2>&1 | grep 'version "21' &&
    [ "$(iso curl -s "$URL/actuator/health" | jq -r .status)" = UP ] && echo "health is UP" &&
    [ "$(db -c "select count(*) > 0 from pg_stat_activity where datname = '$DB' and application_name like 'PostgreSQL JDBC%'")" = t ] && dk exec "$REDIS" redis-cli client list | grep -q 'lib-name=Lettuce' && echo "app uses our database and cache"
}
doctor() { CHECKED=; checks > "${EVIDENCE:?run Launch first}/doctor.txt" 2>&1 && CHECKED=$RUN; cat "$EVIDENCE/doctor.txt"; gate; }
doctor
```

Expect six lines. The checks stop at the first that fails, `doctor` then exits 1, and every helper refuses to run, also those that write to the database.

## Drive

[features/README.md](features/README.md) has the helpers and lists each feature. Run the files your change touches, or all five for a change to configuration or shared code.

## Evidence

Everything goes in `$EVIDENCE`, outside the repository. Pair each response with the database rows: a refused write must also leave the rows as they were.

## Clean up

```sh
ours() { dk ps -aq --filter "label=verify=$RUN"; }
clean() {
  local i left; CHECKED=; [ -n "$RUN" ] && [ -f "$RUN/procs" ] || { echo "nothing was launched"; return 1; }
  for i in $(pgrep -f "$RUN/"); do track "$i"; done
  alive | xargs kill 2> /dev/null; for i in $(seq 30); do [ -z "$(alive)" ] && break; sleep 0.5; done; alive | xargs kill -9 2> /dev/null; sleep 0.2
  for i in $(ours); do dk rm -f -v "$i"; done
  left=$(ours) && [ -z "$left$(alive)" ] || { echo "STILL RUNNING: $left $(alive)"; return 1; }
  echo "all processes and containers stopped"; rm -rf "$RUN"; RUN= APP= PG= REDIS=
  ls "$EVIDENCE"; echo "evidence: $EVIDENCE"; git --no-optional-locks -C "$REPO" status --short
}
clean
```

Expect `all processes and containers stopped`. This also works after a crash or a failed Launch: every container carries this run's label. The checkout must show only your own changes. The pulled images stay.

## Report

Give each command and the output that proves the change, and the evidence path. Quote `app.log` if startup failed. Say that live sign-in was not covered, and that signed-in calls used a test principal.
