# Spring Todo API

Manage personal tasks through a Spring REST API backed by PostgreSQL and Redis. Users sign in through shared OIDC. After starting the server, explore requests in Swagger UI at `/swagger-ui.html` or read the OpenAPI definition at `/v3/api-docs`.

![A checked task card between two stacks of green cards.](docs/images/cover.jpg)

## Run locally

Use Java 21, PostgreSQL, Redis, and [Portless](https://github.com/vercel-labs/portless).

```shell
cp dev.properties.example dev.properties   # then fill it in; keep it out of Git
make dev                                   # or ./gradlew bootRun
```

The shared provider rejects localhost callbacks, so proxy the server through an HTTPS
origin on a host you control and use that origin throughout. In the
[operator console](https://auth.lucasarango.space/account/operator), create a
confidential web client per environment with authorization code, PKCE (S256),
`client_secret_basic`, scopes `openid profile email`, and the callback
`<origin>/login/oauth2/code/sidequest`. Start login at
`<origin>/oauth2/authorization/sidequest`.

`TODO_OWNER_SUBS` lists the shared user IDs allowed in, comma-separated. An empty list
fails startup, and other signed-in users get `403`.

`POST`, `PATCH` and `DELETE` need a session-bound CSRF token as well as the session
cookie. `GET /logout` returns a form with that token in its `_csrf` field; send it as the
`X-CSRF-TOKEN` header.

## Deploy

Set the variables from `dev.properties.example` in the host's secret store.
`nixpacks.toml` starts the built JAR on `PORT` (8080 by default). The app trusts forwarded
headers, so the ingress must set them and block client-supplied ones. Readiness does not
check the database or Redis: use `/actuator/health`, then confirm a login.

## Test

With JDK 21 and a running Docker engine:

```shell
./gradlew check bootJar httpTest
```

`httpTest` starts disposable PostgreSQL and Redis containers. No credentials are needed.

Licensed under the [MIT License](LICENSE).
