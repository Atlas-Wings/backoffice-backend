# backoffice-backend

Backend API for the Atlas Wings back office (bookings, clients, payments).
Built with Spring Boot 4 and Java 21, with PostgreSQL 18 as the database.

Status: setup only. No business features yet. Login, roles and 2FA come with Module 1.

## Requirements

- Java 21
- Docker (for the local database and for tests)

You do not need to install Maven. Use the Maven wrapper (`./mvnw`, or `mvnw.cmd` on Windows).

## Run locally

```bash
./mvnw spring-boot:run
```

This starts the Postgres container from `compose.yaml` for you and runs the app on http://localhost:8080.
You can also start the database yourself with `docker compose up -d`.

Check that it works:

```bash
curl http://localhost:8080/actuator/health
curl http://localhost:8080/api/ping
```

## API docs (Swagger, local only)

Run the app locally, then open http://localhost:8080/swagger-ui.html (raw OpenAPI JSON: http://localhost:8080/v3/api-docs).
Swagger is on only for local runs and tests. The `prod` profile turns it off, so these pages do not exist in production.

## Run tests

```bash
./mvnw verify
```

Tests start a temporary Postgres with Testcontainers, so Docker must be running.

No Java 21 on your PC? Run the tests inside Docker instead (Docker must be running):

```bash
docker run --rm -v "$PWD":/workspace -w /workspace \
  -v /var/run/docker.sock:/var/run/docker.sock \
  -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal \
  eclipse-temurin:21-jdk ./mvnw -B verify
```

## Build the Docker image

```bash
docker build -t backoffice-backend .
```

The image uses the `prod` profile, so you must pass the database variables:

```bash
docker run -p 8080:8080 \
  -e SPRING_DATASOURCE_URL=jdbc:postgresql://host:5432/backoffice \
  -e SPRING_DATASOURCE_USERNAME=... \
  -e SPRING_DATASOURCE_PASSWORD=... \
  backoffice-backend
```

The image runs as a non-root user and has a Docker `HEALTHCHECK` on the readiness probe.

## Deploy

Every push to `main` runs `.github/workflows/ci-cd.yml`: build & test, then build & push the Docker image, then deploy to the VPS. See [deploy/README.md](deploy/README.md).

## Environment variables

See `.env.example`. Never commit real secrets.

| Variable | Description | Local default |
| --- | --- | --- |
| `SPRING_PROFILES_ACTIVE` | Empty for local, `prod` in production | (empty) |
| `SPRING_DATASOURCE_URL` | JDBC URL of the database | `jdbc:postgresql://localhost:5432/backoffice` |
| `SPRING_DATASOURCE_USERNAME` | Database user | `backoffice` |
| `SPRING_DATASOURCE_PASSWORD` | Database password | `backoffice` (local only) |
| `SERVER_PORT` | HTTP port | `8080` |
| `APP_TIME_ZONE` | Business time zone (JVM default; API and database stay in UTC) | `Africa/Casablanca` |

In the `prod` profile the database variables have no defaults: the app will not start if one is missing.

## Times

Rule: the API stores and sends times in UTC (ISO-8601 with `Z`, e.g. `2026-11-30T14:03:41Z`); the frontend converts them to `Africa/Casablanca` for display.

## Endpoints

Public (no login):

- `GET /api/ping` - simple check that the API answers
- `GET /actuator/health` - overall status
- `GET /actuator/health/liveness` - liveness probe
- `GET /actuator/health/readiness` - readiness probe

Everything else is denied (403) until Module 1 adds login.

## Database migrations

Flyway runs migrations from `src/main/resources/db/migration` on startup.
`V1__baseline.sql` is empty on purpose. Add new files as `V2__description.sql`, `V3__...`, and so on.
Never edit a migration that has already run.
