## Verify

Run `./gradlew check bootJar httpTest` with JDK 21 installed and Docker running (about
15 seconds with cached images). It uses mock OIDC principals and does not verify live
sign-in or deployment.

## Conventions

- **Scripts:** before adding a script file or a script entry that runs one, try a flag of an existing tool, its config, a maintained plugin, a one-line native command, then a test in the existing runner. A custom script is only for repo-specific behavior: its first comment says which native option failed and why, it has a test, and the PR quotes that comment.
- **Libraries:** before hand-writing general-purpose code, use a maintained, typed library, preferring existing dependencies. A PR that adds a dependency says why; a PR that hand-writes covered functionality names the library and why it didn't fit.
- **Tests:** first state the behavior protected, a credible mistake it should catch, and an independently justified expected result. Test contracts, not internals; don't repeat implementation logic in assertions or mocks. Never delete or weaken a failing test to make the suite pass.

## Data and security

- Hibernate only validates the schema. Add a versioned Flyway migration; do not switch to automatic schema updates to bypass a failure.
- `baseline-on-migrate` can mark a nonempty database without Flyway history as V1 without running it. Compare the schema with `V1__create_todos.sql` before adopting an existing database.
- Back up data before destructive migrations. Redeploying an older JAR does not reverse them.
- `./gradlew mapOwners` assigns pre-OIDC todos to verified shared user IDs. It rolls back unless run with `--args=--apply`. Back up and stop old writers first.
- Ownership comes only from the verified ID token subject, never from email. Missing IDs and other owners' IDs both return `404`, including on cache hits.
- Keep credentials and personal data out of security and SQL logs.
