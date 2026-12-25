# Access without a login

Todos are private. A caller without a session must not read or change anything, and only health, the API description and the login pages are open.

## Sub-features

- Reads go to the login page.
- Writes without a CSRF token are refused.
- Operations details are not public.

## How to get to it (user POV)

Open `/todos` without signing in.

## Driving it with curl

Preconditions: the helpers from [README.md](README.md), with the old todo in the database:

```sh
sql -c 'select id, content, completed from todos'
```

1. Read the list and one todo. Expect `302` twice.

   ```sh
   status_of "$URL/todos"; status_of "$URL/todos/1"
   ```

2. Create, complete and delete without a session. Expect `403` three times, and the row exactly as before.

   ```sh
   status_of -H 'content-type: application/json' -d '{"content":"x"}' "$URL/todos"
   status_of -X PATCH -H 'content-type: application/json' -d '{"completed":true}' "$URL/todos/1"; status_of -X DELETE "$URL/todos/1"
   sql -c 'select id, content, completed from todos'
   ```

3. Repeat the create and the delete with a valid CSRF token, but no login. Expect `302` twice and the same row: the login rule holds without the token's help.

   ```sh
   gate && web -D "$EVIDENCE/logout.head" "$URL/logout" > "$EVIDENCE/logout.html"
   cookie=$(sed -n 's/^Set-Cookie: \(JSESSIONID=[^;]*\).*/\1/p' "$EVIDENCE/logout.head"); token=$(sed -n 's/.*name="_csrf"[^>]*value="\([^"]*\)".*/\1/p' "$EVIDENCE/logout.html"); echo "token length ${#token}"
   status_of -H "Cookie: $cookie" -H "X-CSRF-TOKEN: $token" -H 'content-type: application/json' -d '{"content":"x"}' "$URL/todos"
   status_of -X DELETE -H "Cookie: $cookie" -H "X-CSRF-TOKEN: $token" "$URL/todos/1"; sql -c 'select id, content, completed from todos'
   ```

4. Ask for build details and for an endpoint that is not exposed. Expect `302` twice.

   ```sh
   status_of "$URL/actuator/info"; status_of "$URL/actuator/env"
   ```

5. Read the public API description. Expect the two paths with their methods.

   ```sh
   web "$URL/v3/api-docs" | jq -c '.paths | map_values(keys)'
   ```

## Gotchas

- A token length of `0` means that step 3 proved nothing: the refusal then came from the missing token.
- A `302` goes to the login page. It does not show that the todo exists.
