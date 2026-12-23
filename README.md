# Spring Todo API

A REST API with shared OIDC login for personal todos, backed by PostgreSQL and Redis.
See the [API contract](docs/api.md), [operations guide](docs/operations.md), and [feature roadmap](ROADMAP.md).

## Run locally

Use Java 21, PostgreSQL, Redis, and [Portless](https://github.com/vercel-labs/portless).
Copy the configuration and fill in the database, Redis, and shared OIDC values before starting:

```shell
cp dev.properties.example dev.properties
make dev
```

`make dev` runs Spring through Portless. Alternatively run `./gradlew bootRun`.
For browser sign-in, proxy the local server through a reachable HTTPS origin on a
non-loopback host you control. The shared provider rejects localhost web callbacks.
For example, replace `todo-dev.example.com` with your actual development host,
register `https://todo-dev.example.com/login/oauth2/code/sidequest` on a separate
confidential web client, and start login at
`https://todo-dev.example.com/oauth2/authorization/sidequest`.
Use the same origin throughout and configure trusted forwarded headers as described
in the [operations guide](docs/operations.md).

## Configuration

[dev.properties.example](dev.properties.example) lists the required database, Redis,
and shared OIDC settings. The app imports `dev.properties` from the working directory;
keep it ignored and store deployment credentials in the hosting platform's secret store.

## Verify

Use an installed JDK 21 and a running Docker engine. Gradle does not download the JDK.
Run the same checks as CI with:

```shell
./gradlew check bootJar httpTest
```

`check` runs Spotless and the tests with H2 in PostgreSQL mode and an in-memory cache.
`bootJar` packages the app. `httpTest` reruns the HTTP contracts with PostgreSQL 17
and Redis 7 on disposable ports, including Flyway migrations, Redis serialization,
expiry and rollback checks. Spring Boot starts and stops the containers through
Testcontainers. Docker is required for this task. No local service credentials or
`TEST_*` settings are needed. Both suites use test OIDC principals.

Licensed under the [MIT License](LICENSE).
