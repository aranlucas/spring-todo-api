# API contract

Sign in through `/oauth2/authorization/sidequest`. Todo operations use the resulting
OIDC browser session; this service does not configure bearer-token authentication.
Swagger UI (`/swagger-ui.html`) and OpenAPI (`/v3/api-docs`) are public.

## Todos

| Method and path | Result |
| --- | --- |
| `GET /todos` | A Spring Data page of the signed-in user's todos. `page` is zero-based; `size` defaults to 20 and is capped at 100. Default ordering is `id,asc`; override with `sort`. |
| `POST /todos` | `201` with the created todo. JSON body: `{"content":"Ship the API"}`. Content must be nonblank and at most 255 characters; invalid content returns `400`. |
| `GET /todos/{id}` | `200` with the owned todo, otherwise `404`. |
| `DELETE /todos/{id}` | `204` on deletion, otherwise `404`. |

Todo responses contain `id` and `content`, never the owner's subject. List responses
place those records in `content` alongside pagination metadata.

For a read using an existing session cookie jar, substitute your HTTPS development host.

```shell
curl --cookie cookies.txt \
  'https://todo-dev.example.com/todos?page=0&size=20&sort=id,asc'
```

## Security requirements

Todo access requires a verified ID token whose exact subject is in
`TODO_OWNER_SUBS`. Other signed-in users receive `403`. Email has no effect on
ownership. Clients cannot choose an owner. Missing IDs and other owners' IDs
both return `404`, including on cache hits. Invalid sort properties return `400`.

CSRF protection remains enabled for browser sessions. POST and DELETE require a
valid session-bound CSRF token in addition to the session cookie; a cookie alone
returns `403`. The service currently provides no dedicated token-discovery endpoint.
An API client integration must account for token delivery before relying on writes;
the HTTP tests supply tokens through Spring Security test support.
