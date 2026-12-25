# Migrations

Flyway changes the database when the app starts. Old todos belong to an email address and have no owner yet; they must survive.

## Sub-features

- Upgrade a version 1 database that has data.
- Create every table in an empty database.

## How to get to it (user POV)

Nobody sees it. A deploy starts the new jar on the existing database.

## Driving it with psql

Preconditions: the helpers from [README.md](README.md). Launch made a version 1 database with one old todo, then started the app on it.

1. Read the history and the old row. Expect versions `1`, `2` and `3`, then `1|Keep me|legacy@example.test|t|f`: the row is kept, has no owner and is not completed.

   ```sh
   sql -c 'select version from flyway_schema_history order by installed_rank' -c 'select id, content, email, owner_sub is null, completed from todos'
   ```

2. Start the jar on an empty database. Expect `UP`, a passed Doctor, the versions `1`, `2` and `3`, and `0` todos.

   ```sh
   restart fresh; sql -c 'select version from flyway_schema_history order by installed_rank' -c 'select count(*) from todos'
   ```

3. Try a row that has no owner and no email. Expect an error that names `todos_have_owner`.

   ```sh
   sql -c "insert into todos (id, content) values (7, 'nobody')"
   ```

4. Go back to the first database. Expect `UP`, a passed Doctor and the old row, still there after a second start.

   ```sh
   restart todos; sql -c 'select id, content from todos'
   ```

## Gotchas

- A new migration needs its own old row that would break it. Add it to Launch's `insert` for your run.
- `baseline-on-migrate` marks a database without history as version 1 and does not run `V1`.
