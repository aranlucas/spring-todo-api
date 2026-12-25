# Todos

A signed-in owner creates, lists, completes, reopens and deletes todos. Other owners get `404`.

## Sub-features

- Create, with text of 1 to 255 characters.
- List in pages.
- Complete and reopen.
- Delete once.
- Owners are kept apart, also in the cache.

## How to get to it (user POV)

Call `/todos` with a signed-in session and its CSRF token.

## Driving it with Gradle

Preconditions: the helpers from [README.md](README.md).

1. Run the HTTP contracts on their own PostgreSQL and Redis containers, with a test principal. Expect `exit 0`, then a line with `tests="24"`, `skipped="0"`, `failures="0"` and `errors="0"`.

   ```sh
   gate && { gradle httpTest > "$EVIDENCE/httptest.log" 2>&1; echo "exit $?"; grep -o '<testsuite .*errors="[0-9]*"' "$COPY"/build/test-results/httpTest/*.xml; }
   ```

2. If you changed a controller, the service or the cache, first add the case that would break it to `TodosHttpIntegrationTests`: another owner's ID (`404`), blank or 256-character text (`400`), `{"completed":null}` (`400`), a repeated delete (`404`). Then clean up, launch again and repeat step 1.

## Gotchas

- This does not go through the running jar: a real session needs the real provider.
- The count of tests changes when you add one.
