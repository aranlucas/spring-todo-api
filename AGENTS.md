## Local verification

Run `./gradlew check bootJar httpTest` with JDK 21 installed and Docker running.
Allow about 15 seconds with cached images and dependencies, longer on first pull.
This checks formatting, tests H2 and disposable PostgreSQL/Redis, and packages the jar.
It uses mock OIDC principals and does not verify live sign-in or deployment.

## Scripts: native first

Before adding a script file (`scripts/`, `bin/`, `tools/`, root `*.sh|*.py|*.mjs`) or a package script that runs one, take the first rung that works:

1. A flag or subcommand of a tool the repo already uses (`<tool> --help`).
2. Declarative config for that tool (`build.gradle`, `settings.gradle`, `gradle.properties`).
3. A maintained plugin for that tool.
4. A one-line Gradle task that calls a native command.
5. A test in the existing runner (JUnit Platform via Gradle and spring-boot-starter-test), for anything that asserts.
6. A custom script, only for behavior specific to this repo. Its first comment names the native rung it couldn't use and why. It has a test in the existing runner, and the PR that adds it quotes that comment.

## Code: libraries first

Before hand-writing general-purpose code, use a well-maintained library: actively released, widely adopted, typed, and a fit for this stack. Reach for one already in the dependencies first. Write custom code for domain logic and for the glue no library covers. A PR that adds a dependency says why it was picked; a PR that hand-writes something a library covers names the library and why it didn't fit.

- Persistence and pagination → Spring Data JPA (`JpaRepository`, `Pageable`).
- Request validation → Jakarta Bean Validation through `spring-boot-starter-validation`.
- Caching → Spring Cache and the existing Redis integration.
- Database migrations → Flyway through the existing Spring Boot starter and PostgreSQL support.

## Tests worth maintaining

- Before adding a test, name the specific behavior it protects, a credible regression it catches, and the independent basis for its expected result.
- Prefer small, fast, reliable tests whose failures identify the broken behavior. Use integration/E2E tests for interactions isolated tests cannot establish.
- Do not reproduce implementation logic in assertions or mocks.
- Protect contracts, not incidental internal structure.
- Distinguish temporary development scaffolding from checks worth maintaining.
- Never delete or weaken a failing test just to make the suite pass.
