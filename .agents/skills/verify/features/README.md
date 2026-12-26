# Features

| File | Covers | Run it when you change |
| --- | --- | --- |
| [migrations.md](migrations.md) | upgrading an old database, an empty one | `db/migration`, `Todo.java` |
| [access.md](access.md) | what a signed-out caller can do | `SecurityConfig.java`, endpoints |
| [sign-in.md](sign-in.md) | login redirect, callback | `SecurityConfig.java`, proxy settings |
| [todos.md](todos.md) | create, list, complete, delete | `todo/`, `CacheConfig.java` |
| [operations.md](operations.md) | health, refused startup | `application.yml`, configuration |

## Preconditions for every file

Launch and Doctor from [SKILL.md](../SKILL.md) passed in this shell. Then paste the helpers. They refuse to run until Doctor has passed.

```sh
sql() { gate && db "$@"; }
web() { gate && iso curl -s "$@"; }
status_of() { web -o /dev/null -w '%{http_code}\n' "$@"; }
stop_app() { gate && processes require "$APP" && processes stop && CHECKED=; }
restart() { gate || return 1; [ "$1" = todos ] || dk exec "$PG" createdb -h 127.0.0.1 -U postgres "$1" || return 1; stop_app && start "$1" && doctor; }
refused() {
  local p i; gate || return 1; app "$@" > "$EVIDENCE/refused.log" 2>&1 < /dev/null & p=$!
  for i in $(seq 60); do kill -0 "$p" 2> /dev/null || break; sleep 1; done; if kill -0 "$p" 2> /dev/null; then processes stop "$p" || return 1; echo "FAILED: it started"; fi; wait "$p"; echo "exit $?"
}
```

`sql` queries the run's own database. `restart NAME` starts the jar again on that database, creates it if it is not `todos`, and runs Doctor. `refused SETTING=VALUE` starts a second jar with a bad setting and waits for it to exit.

## Proof rules

- Give the response and the rows together.
- Leave the run on database `todos` when a file is done.
