# Operations

## Deployment

Provision PostgreSQL and Redis. At [the shared operator console](https://auth.aranlucas.workers.dev/account/operator)
create a confidential web client per environment with authorization code, PKCE
(S256), client_secret_basic and scopes `openid profile email`. Register the exact
Spring callback `<origin>/login/oauth2/code/sidequest`. Every web origin must
use HTTPS and a non-loopback host, including [local development](../README.md#run-locally). POST /logout ends only
the local session. No provider logout URL or API resource is required.

Set [the required variables](../dev.properties.example) in the host secret store.
Use the issued `SIDEQUEST_CLIENT_ID` and `SIDEQUEST_CLIENT_SECRET`. Set
`TODO_OWNER_SUBS` to the existing personal account's shared user ID (comma-separated
for multiple owners). Empty lists fail startup. Sign-up is closed. Each owner sees
only their own records. The issuer is fixed at
`https://auth.aranlucas.workers.dev/api/auth` and only RS256 is accepted. Spring exchanges the code with HTTP Basic, validates
the ID token, then fetches profile claims from `/api/auth/oauth2/userinfo` with
the access token. A mismatched UserInfo subject fails login. Only the verified
ID token subject determines ownership.

[nixpacks.toml](../nixpacks.toml) selects Java 21 and starts
`build/libs/spring-todo-api.jar` on the host-provided `PORT`; without it the app
uses port 8080. Verify that the deployment uses this configuration and builds the
JAR before startup. The application trusts forwarded headers, so the ingress must
set them correctly for HTTPS login redirects and prevent client-supplied spoofing.

## Health

Health endpoints are public and hide component details. `/actuator/health` reports
aggregate health, including configured database and Redis checks.
`/actuator/health/liveness` and `/actuator/health/readiness` expose Spring Boot's
process-state probes. The current configuration does **not** explicitly include
database or Redis health in the readiness group; readiness alone does not prove
dependency availability. Confirm login and an authenticated todo read after rollout.

Only `health` and `info` are exposed through Actuator, and `info` still requires
authentication. Retain access controls when exposing additional endpoints.

## Schema changes and recovery

Add versioned migrations under `src/main/resources/db/migration` (next:
`V3__description.sql`). Hibernate validates the schema; do not switch to automatic
schema updates to bypass a migration failure. Run `./gradlew check` before deployment.

`baseline-on-migrate` is enabled at version 1: a nonempty database without Flyway
history can be marked as V1 without running the initial migration. Before adopting
an existing database, compare it with
[V1__create_todos.sql](../src/main/resources/db/migration/V1__create_todos.sql).

Back up data before destructive migrations and use an expand/contract rollout when
old and new application revisions must coexist. For an application-only regression,
redeploy the last known-good revision only if it is compatible with the current
schema. Database rollback requires a reviewed compensating migration or a deliberate
backup restore; redeploying an older JAR does not reverse migrations.

On startup failure, distinguish Flyway history/checksum errors from Hibernate schema
validation errors. Inspect the failure and current schema before changing migration
history. Avoid verbose security or SQL logs containing credentials or personal data.

## Move existing todos

Back up the database and stop old writers before V2. Test on an isolated copy first.
V2 adds owner_sub and keeps the legacy email for reconciliation. Unmapped records
stay invisible. New records have no email. Old Redis entries expire separately.
Do not roll back to an email-based build after new writes.

After Flyway V2, prepare a private UTF-8 file outside the checkout with one line
per distinct legacy email, exact email then a tab then the verified shared user ID,
without a header. Independently confirm the owner in the operator console. Never
infer ownership from the current email claim. Mapping reads only the file,
allowlist and database. It requires no login or token claims. Export `TODO_MAPPING_FILE` (absolute
path), `TODO_OWNER_SUBS`, `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`
and `SPRING_DATASOURCE_PASSWORD` in the shell. The task does not load dev.properties.

```sh
./gradlew mapOwners
./gradlew mapOwners --args=--apply
./gradlew mapOwners
```

The first run rolls back. Review the count before applying. Missing or extra
emails, duplicate sources or targets, unlisted subjects and conflicting previous
assignments abort the transaction. The final run should report zero changes.
Keep the same complete mapping for retries. Secure or remove the local file afterwards.
