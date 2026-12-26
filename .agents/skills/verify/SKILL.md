---
name: verify
description: Verify Spring Todo API by running the packaged jar on throwaway PostgreSQL and Redis containers, then attacking its migrations, login redirect, access rules and startup checks over HTTP. Use before shipping a change to endpoints, security, migrations, caching or configuration; skip for docs-only or test-only changes.
---

# Verify Spring Todo API

`./gradlew check` covers the suites. This runs the real jar the way the host does. No secrets are needed. Real sign-in needs the shared Sidequest account, and the issuer is fixed in code, so signed-in calls go through `httpTest`.

## Launch

Needs Python 3, Docker, JDK 21, `curl`, `jq` and `lsof`. Run everything from the repository root in one zsh or bash shell. The run builds a copy of your working tree without ignored or `.env*` files, so it never reads `dev.properties`. It uses a temporary home and Gradle folder, two containers of its own and free ports, so two runs can go side by side. The first build downloads Gradle and all libraries.

```sh
valid_run() {
  [ -n "${RUN:-}" ] && [ -n "${EVIDENCE:-}" ] && [ -n "${OWNER:-}" ] &&
    [ "$(cd "$RUN" && pwd -P)" = "$RUN" ] && [ "$(cd "$EVIDENCE" && pwd -P)" = "$EVIDENCE" ] &&
    [ -f "$RUN/.verify-run" ] && [ ! -L "$RUN/.verify-run" ] && printf '%s\n' "todo" "$RUN" "$EVIDENCE" "$OWNER" | cmp -s - "$RUN/.verify-run"
}
prepare() {
  RUN= EVIDENCE= OWNER= CHECKED=
  RUN=$(mktemp -d "${TMPDIR:-/tmp}/verify.XXXXXXXXXX") && [ -n "$RUN" ] && RUN=$(cd "$RUN" && pwd -P) &&
    EVIDENCE=${VERIFY_EVIDENCE:-$(mktemp -d "${TMPDIR:-/tmp}/verify.XXXXXXXXXX")} && [ -n "$EVIDENCE" ] && mkdir -p "$EVIDENCE" && EVIDENCE=$(cd "$EVIDENCE" && pwd -P) || return 1
  case "$EVIDENCE/" in "$RUN/"*) return 1;; esac
  OWNER=${RUN##*/}-$$
  printf '%s\n' "todo" "$RUN" "$EVIDENCE" "$OWNER" > "$RUN/.verify-run" && valid_run || return 1
  : > "$RUN/procs" || return 1
  printf 'RUN=%q EVIDENCE=%q OWNER=%q\n' "$RUN" "$EVIDENCE" "$OWNER"
}
processes() {
  valid_run && python3 - "$RUN" "$$" "$@" <<'PYTHON'
import os, subprocess, sys, time
from pathlib import Path
run, shell, mode, *args = sys.argv[1:]
records = Path(run, "procs")
def read(*cmd):
    return subprocess.check_output(cmd, text=True, errors="replace").splitlines()
def check(ok):
    if not ok: sys.exit("Incomplete inspection or stale process identity")
def scan():
    rows = [line.split(None, 2) for line in read("ps","-ww","-axo","pid=,ppid=,lstart=,command=")]
    table = {pid: (parent, info) for pid, parent, info in rows}
    cwd = read("lsof","-nP","-a","-u",str(os.getuid()),"-d","cwd","-Fpn")
    dirs = {}
    for line in cwd:
        if line.startswith("p"): current = line[1:]
        if line.startswith("n/"): dirs[current] = line[1:]
    check({shell, str(os.getpid())} <= table.keys() & dirs.keys())
    check(records.is_file() and not records.is_symlink())
    saved = dict(line.split(" ",1) for line in records.read_text().splitlines())
    for pid in saved.keys() | (set(args) if mode == "check" else set()):
        if not pid: continue
        try: os.getpgid(int(pid))
        except ProcessLookupError: continue
        check(pid in table and (pid not in saved or table[pid][1] == saved[pid]))
    live = set()
    for pid, (parent, info) in table.items():
        if parent == shell and info.endswith(" -jar "+run+"/app/build/libs/spring-todo-api.jar") and " -Duser.home="+run+"/home " in info: live.add(pid)
    check(saved.keys() & table.keys() <= live)
    if mode == "check": check((not live or args[0] in live) and (args[0] not in table or args[0] in live))
    check(all(pid in live for pid,path in dirs.items() if (path+"/").startswith(run+"/")))
    if mode in ("record","require"): check(live == set(args) and len(args)==1)
    if mode == "require": check(set(saved) == live)
    if mode in ("record","stop"):
        records.write_text("".join(p+" "+table[p][1]+"\n" for p in live))
    return live
live = scan()
if mode == "empty": check(not live)
if mode == "stop":
    targets = set(args) if args else live
    check(targets <= live)
    for pid in targets:
        if pid in scan(): os.kill(int(pid), 15)
    for _ in range(30):
        if not (targets & scan()): break
        time.sleep(.2)
    else: sys.exit("Still running")
PYTHON
}
DOCKER=$(docker context inspect -f '{{.Endpoints.docker.Host}}'); JDK=$(/usr/libexec/java_home -v 21 2> /dev/null || java -XshowSettings:properties -version 2>&1 | sed -n 's/^ *java.home = //p')
iso() { env -i PATH="$JDK/bin:$PATH" JAVA_HOME="$JDK" HOME="${RUN:?}/home" TMPDIR="${TMPDIR:-/tmp}" "$@" < /dev/null; }
dk() { iso DOCKER_HOST="$DOCKER" DOCKER_CONFIG="$RUN/docker" docker "$@"; }
box() { dk run -d --label "verify=$RUN" "$@"; }
gradle() { (cd "$COPY" && iso DOCKER_HOST="$DOCKER" DOCKER_CONFIG="$RUN/docker" GRADLE_USER_HOME="$RUN/gradle" JAVA_TOOL_OPTIONS="-Duser.home=$RUN/home" ./gradlew --no-daemon "$@"); }
files() { comm -23 <(git --no-optional-locks -C "$REPO" ls-files -co --exclude-standard | sort -u) <(git --no-optional-locks -C "$REPO" ls-files -d | sort -u) | grep -vE '(^|/)\.env'; }
sums() { files | (cd "$REPO" && tr '\n' '\0' | xargs -0 shasum 2> /dev/null); }
db() { dk exec "$PG" psql -h 127.0.0.1 -U postgres -d "$DB" -v ON_ERROR_STOP=1 -At "$@"; }
listens() { local out; out=$(iso lsof -nP -a -p "$APP" -iTCP -sTCP:LISTEN -Fn) && printf '%s\n' "$out" | sed -n 's/^n//p'; }
app() { cd "$RUN/work" && exec env -i PATH="$PATH" HOME="$RUN/home" SERVER_ADDRESS=127.0.0.1 PORT=0 REDIS_URL="redis://$(dk port "$REDIS" 6379/tcp)" \
  SPRING_DATASOURCE_URL="jdbc:postgresql://$(dk port "$PG" 5432/tcp)/$DB" SPRING_DATASOURCE_USERNAME=postgres SPRING_DATASOURCE_PASSWORD=verify \
  SIDEQUEST_CLIENT_ID=verify SIDEQUEST_CLIENT_SECRET=verify TODO_OWNER_SUBS=owner-sub "$@" "$JDK/bin/java" -Duser.home="$RUN/home" -Dhttps.proxyHost=127.0.0.1 -Dhttps.proxyPort=9 -jar "$JAR"; }
start() {
  local i; CHECKED=; DB=$1; app >> "$EVIDENCE/app.log" 2>&1 < /dev/null & APP=$!
  for i in $(seq 120); do kill -0 "$APP" 2> /dev/null || return 1; [ -n "$(listens)" ] && break; sleep 0.5; done
  processes record "$APP" || return 1
  URL=http://$(listens) && [ "${URL%:*}" = http://127.0.0.1 ] || return 1
  iso curl -s --retry 30 --retry-delay 1 --retry-all-errors "$URL/actuator/health"; echo
}
launch() {
  local i; prepare || return 1
  REPO=$PWD APP= PG= REDIS= URL= SUMS= DB= CHECKED=; COPY=$RUN/app JAR=$RUN/app/build/libs/spring-todo-api.jar
  [ -n "$DOCKER" ] && mkdir -p "$EVIDENCE" "$RUN/home" "$RUN/docker" "$RUN/work" "$RUN/gradle/init.d" "$COPY" || return 1
  SUMS=$(sums); files | tar -C "$REPO" -cf - -T - | tar -xf - -C "$COPY" || return 1
  echo "allprojects { tasks.withType(Test).configureEach { systemProperty 'user.home', '$RUN/home' } }" > "$RUN/gradle/init.d/home.gradle"
  gradle -q bootJar > "$EVIDENCE/build.log" 2>&1 || return 1
  PG=$(box -p 127.0.0.1::5432 -e POSTGRES_PASSWORD=verify -e POSTGRES_DB=todos postgres:17-alpine 2>> "$EVIDENCE/build.log") && REDIS=$(box -p 127.0.0.1::6379 redis:7-alpine 2>> "$EVIDENCE/build.log") || return 1
  DB=todos; for i in $(seq 60); do db -c 'select 1' > /dev/null 2>&1 && break; sleep 1; done
  db -q -c "$(cat "$COPY/src/main/resources/db/migration/V1__create_todos.sql")" -c "insert into todos (id, content, email) values (1, 'Keep me', 'legacy@example.test')" && start todos
}
launch && echo "launch 0" || { echo "launch failed"; false; }
```

`"status":"UP"` and `launch 0` mean something answers; Doctor proves that it is this app. The database starts at version 1 with one old todo, so this start also ran the later migrations. If it failed, read `build.log` and `app.log` in `$EVIDENCE`, clean up and stop. Clean up before you launch again.

## Doctor

```sh
gate() { valid_run && [ "$CHECKED" = "$RUN" ] || { echo "STOP: Doctor has not passed" >&2; return 1; }; }
is() { dk inspect -f '{{.State.Running}} {{index .Config.Labels "verify"}} {{range .NetworkSettings.Ports}}{{range .}}{{.HostIp}}{{end}}{{end}}' "$1"; }
checks() {
  pg_state=$(is "$PG") && redis_state=$(is "$REDIS") && [ "$pg_state" = "true $RUN 127.0.0.1" ] && [ "$redis_state" = "true $RUN 127.0.0.1" ] && echo "containers are ours" &&
    [ -n "$APP" ] && processes require "$APP" && [ "http://$(listens)" = "$URL" ] && [ "${URL%:*}" = http://127.0.0.1 ] && echo "port is ours, on loopback only" &&
    [ -n "$SUMS" ] && [ "$SUMS" = "$(sums)" ] && echo "$SUMS" | (cd "$COPY" && shasum -c --status) && [ -z "$(find "$COPY/src" "$COPY/build.gradle" -newer "$JAR" -type f)" ] && iso lsof -a -p "$APP" "$JAR" > /dev/null && echo "build is current" &&
    "$JDK/bin/java" -version 2>&1 | grep 'version "21' &&
    [ "$(iso curl -s "$URL/actuator/health" | jq -r .status)" = UP ] && echo "health is UP" &&
    [ "$(db -c "select count(*) > 0 from pg_stat_activity where datname = '$DB' and application_name like 'PostgreSQL JDBC%'")" = t ] && dk exec "$REDIS" redis-cli client list | grep -q 'lib-name=Lettuce' && echo "app uses our database and cache"
}
doctor() { CHECKED=; valid_run || return 1; checks > "${EVIDENCE:?run Launch first}/doctor.txt" 2>&1 && CHECKED=$RUN; cat "$EVIDENCE/doctor.txt"; gate; }
doctor
```

Expect six lines. The checks stop at the first that fails, `doctor` then exits 1, and every helper refuses to run, also those that write to the database.

## Drive

[features/README.md](features/README.md) has the helpers and lists each feature. Run the files your change touches, or all five for a change to configuration or shared code.

## Evidence

Everything goes in `$EVIDENCE`, outside the repository. Pair each response with the database rows: a refused write must also leave the rows as they were.

## Clean up

Use the Launch shell. If inspection fails, keep the run and evidence. Restore access and retry.

```sh
inventory() {
  local rows id owner
  rows=$(dk ps -a --no-trunc --filter "label=verify=$RUN" --format 'table {{.ID}}') || return 1
  [ "${rows%%$'\n'*}" = 'CONTAINER ID' ] || return 1
  IDS=()
  while IFS= read -r id; do
    [ "$id" != 'CONTAINER ID' ] || continue
    [[ "$id" =~ ^[0-9a-f]{64}$ ]] && owner=$(dk inspect -f '{{index .Config.Labels "verify"}}' "$id") && [ "$owner" = "$RUN" ] || return 1
    IDS+=("$id")
  done <<< "$rows"
}
clean() {
  local id; CHECKED=
  [ -n "$DOCKER" ] && valid_run && processes check "$APP" && inventory || return 1
  for id in "$PG" "$REDIS"; do [ -z "$id" ] || case " ${IDS[*]} " in *" $id "*) :;; *) return 1;; esac; done
  processes stop || return 1
  for id in "${IDS[@]}"; do dk rm -f -v "$id" || return 1; done
  inventory && [ "${#IDS[@]}" = 0 ] && processes empty && valid_run && rm -rf "${RUN:?}" || return 1
  RUN=
  echo "all processes and containers stopped"; git --no-optional-locks -C "$REPO" status --short || return 1
  ls -d "$EVIDENCE"
}
clean
```

Expect `all processes and containers stopped`. This also works after a crash or a failed Launch: every container carries this run's label. The checkout must show only your own changes. The pulled images stay.

## Report

Give each command and the output that proves the change, and the evidence path. Quote `app.log` if startup failed. Say that live sign-in was not covered, and that signed-in calls used a test principal.
