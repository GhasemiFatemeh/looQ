# Restroom Queue API

## Release 1.0.2 (2026-12-06)

Gateway HTTP calls are isolated in TurnSms.sendToGateway: serialize the five-field JSON, POST it with an explicit JSON Content-Type and Content-Length, then read the raw response before parsing sendingStatus. Logs include the internal outbox ID, effective endpoint, request byte count, HTTP status, response Content-Type, Server header, raw response body (up to 4000 characters), and elapsed time. Non-JSON HTTP errors such as HTML 413 responses are visible. Transport failures include exception and cause types. Serialized outgoing request JSON is logged, including message text and the exact UTF-8 payload byte count; destination numbers are masked and authorization headers are never logged. Response logs redact the configured token and destination number. Search application logs for `Messenger gateway` to correlate a request with its outcome. Provider acceptance does not confirm delivery to Bale.

This release also includes the parameter-free **Build Now** pipeline and provider `sendingStatus` handling added since 1.0.1. Automatic data deletion remains removed.

## Release 1.0.1 (2026-12-06)

Queue responses include `firstName`; occupied restroom responses include `occupantFirstName`. Frontend integration changes are documented in [FRONTEND_FIRST_NAME_CHANGES.md](docs/FRONTEND_FIRST_NAME_CHANGES.md).

Stored application data is retained indefinitely. The user-pruning SQL script, Jenkins cleanup parameter/stage, and scheduled history/token deletion have been removed. Flyway clean is explicitly disabled. No release or scheduled application task deletes users, reservations, extensions, tokens, audit records, or SMS history. Queue expiry still updates reservation status without deleting records. Tests reset only their isolated Testcontainers database. `DataPreservationTest` checks production sources, migrations, deployment scripts, and Jenkins for destructive operations.

The earlier Jenkins build [#11](http://192.168.16.106:8080/job/restroom-queue-api/11/console) executed the removed user-cleanup stage and reported only the three retained accounts. Removing the script prevents future execution; it does not restore previously deleted records.

SMS uses `messageType=NOTIFICATION`. The approved Jenkins Secret Text credential `looq-sms-gateway` stores the complete Authorization header value (`Bearer …`). The deployment binds it without Groovy interpolation or shell tracing and saves it in the server's mode-600 `.env`; credentials are never committed. A direct gateway test on 2026-12-06 returned HTTP 200 and `sendingStatus=SUCCESS`; handset receipt is not verified by that response.

Java 21 / Spring Boot 4 modular backend, Oracle, Flyway, Spring Data JPA/Hibernate, Spring Security JWT, Springdoc 3, JDBC transaction operations, SSE and Actuator. No frontend. Schema validation is enabled; Flyway alone manages DDL.

## Architecture and data
Feature packages: reservation (state machine, allocation and queue transactions), restroom (JPA entity and locking repository), dashboard (DTOs and waiting-time simulation), notification (after-commit SSE), user (user entity), config (clock, scheduling, CORS/bootstrap). Existing authentication classes remain in the base package. JDBC updates participate in the same JPA transaction and connection as the pessimistic room locks. Entities are never returned by controllers.

V1 creates users/hashed refresh tokens. V2 adds two initial restrooms, reservation/ticket and queue sequences, extension idempotency records, audit records, foreign keys, checks and Oracle function-based unique indexes. Only one active reservation per user and one READY/IN_USE reservation per restroom are allowed. Usernames are ASCII, normalized lowercase, and unique through LOWER(TRIM(username)). UUIDs use VARCHAR2(36). Timestamps use UTC Instant and Oracle TIMESTAMP WITH TIME ZONE.

## State machine and allocation
WAITING -> READY/CANCELED; READY -> IN_USE/CANCELED/EXPIRED; IN_USE -> COMPLETED. READY -> WAITING is allowed only for maintenance reallocation, preserving sequence priority. Terminal reservations never reactivate. Start requires an unexpired READY deadline. Completion is not repeatable: a duplicate receives 409 and never releases the next user's restroom.

Every queue mutation locks BOTH restroom rows with JPA PESSIMISTIC_WRITE in ascending ID order, then reads/changes reservations and allocates within the transaction. Database indexes provide a second invariant boundary. This intentionally serializes a two-restroom office and remains safe across concurrent application requests. FIFO uses Oracle queue_seq, not timestamps. Walk the waiting queue in sequence order and allocate the oldest eligible ticket to currently available rooms. For ANY with both rooms available, preserve the room needed by the next specific-preference ticket and use the other; otherwise choose ascending room ID. Allocate ANY once only. Preference changes while WAITING get a new sequence at the tail.

An occupied room is NEVER freed when its estimate expires. Dashboard marks overtime and uncertainty; only explicit completion or an audited admin override with physicalVacancyConfirmed=true and a reason can release it. Cleaning/out-of-service is rejected for OCCUPIED rooms. Maintenance requeues READY tickets and attempts allocation to another eligible room. Existing WAITING tickets remain.

## Waiting estimates
Dashboard simulates each waiting ticket once over two room timelines. Occupied rooms start with their estimated remaining duration. Overtime or maintenance rooms have an unknown timeline and are unavailable to the estimate. READY rooms include remaining entry grace plus estimated usage. Simulated future starts include the configured entry-grace delay between tickets, a deliberately conservative assumption. ANY chooses the earliest known eligible timeline, using the same specific-preference tie break. Unknown estimates return null with waitingTimeUncertain. No unknown occupied room is advertised as AVAILABLE. Global queuePosition is FIFO among all waiting tickets; each room's queue includes compatible ANY tickets for display, while the simulation counts each ticket once.

## API
All application endpoints use /api/v1 and Bearer authentication except register/login/refresh.

| Method | Path | Purpose |
|---|---|---|
| POST | /auth/register | Public registration, fixed USER role, enabled, 201 |
| POST | /auth/login | Access and refresh token pair |
| POST | /auth/refresh | Consume/rotate refresh token |
| POST | /auth/logout | Revoke all current user's refresh tokens |
| GET | /auth/me | Public current-user fields |
| PUT | /auth/change-password | Current password, new password and confirmation |
| GET | /restrooms | Both room statuses, timing and compatible queues |
| GET | /restrooms/{id} | One room |
| GET | /restrooms/{id}/queue | Public ticket queue |
| GET | /dashboard | serverTime, rooms, global queue, own active reservation and estimates |
| POST | /reservations | restroomPreference: IRANIAN/WESTERN/ANY, estimatedDurationMinutes |
| GET | /reservations/me/active | Own active reservation or empty response |
| GET | /reservations/{id} | Owner-only reservation |
| POST | /reservations/{id}/start | Confirm entry |
| POST | /reservations/{id}/complete | Confirm exit and promote queue |
| POST | /reservations/{id}/cancel | Cancel WAITING/READY |
| POST | /reservations/{id}/extend | Configured increment; required Idempotency-Key header |
| PATCH | /reservations/{id}/preference | New restroomPreference; WAITING only |
| GET | /events | Authenticated SSE |
| GET, POST | /admin/users | Admin list/create; role and enabled set explicitly |
| PATCH | /admin/users/{id} | Admin enable/disable, firstName, lastName |
| PUT | /admin/users/{id}/disable | Compatibility disable endpoint |
| PATCH | /admin/restrooms/{id}/status | AVAILABLE/CLEANING/OUT_OF_SERVICE |
| POST | /admin/reservations/{id}/force-complete | physicalVacancyConfirmed and reason |

Swagger: /swagger-ui/index.html; schema: /v3/api-docs. Health: /actuator/health (no details). Public queue DTOs contain ticket numbers, never another user's identity/history. Reservation details are owner-only. Authentication returns legacy public field names from Oracle (e.g. ID and USERNAME); queue and dashboard DTOs use camelCase.

Business errors use ProblemDetail plus code: ACTIVE_RESERVATION_ALREADY_EXISTS, RESERVATION_NOT_FOUND, RESTROOM_NOT_FOUND, INVALID_RESERVATION_STATE, RESERVATION_EXPIRED, INVALID_DURATION, RESTROOM_OUT_OF_SERVICE, RESERVATION_ACCESS_DENIED, EXTENSION_LIMIT_EXCEEDED, CONCURRENT_MODIFICATION, MAINTENANCE_CONFLICT, USERNAME_ALREADY_EXISTS, PASSWORD_MISMATCH, INVALID_PASSWORD, INVALID_CREDENTIALS, ACCOUNT_DISABLED, REGISTRATION_DISABLED, INVALID_REFRESH_TOKEN, REFRESH_TOKEN_EXPIRED. Invalid input is 400, unauthenticated 401, forbidden 403, missing resource 404 and state conflict 409. No SQL or internal exception is returned.

## Authentication and React
BCrypt passwords: minimum 8 characters and maximum 72 UTF-8 bytes. confirmPassword is never persisted. Refresh tokens use 48 random bytes and SHA-256 hashes in Oracle; rotation locks the user before the token. Password changes revoke refresh tokens and invalidate access tokens by version. Disabling users increments the version and revokes refresh tokens. Every protected request rechecks enabled/version from Oracle, including previous access tokens.

Logout revokes refresh tokens; existing access tokens remain usable until their short expiry unless password/account state changes. Login/register share 10 requests/minute per direct client IP in a bounded in-process limiter. A trusted ingress limiter is required when behind a proxy or using multiple instances. Never place tokens in URLs or logs.

React can use normal JSON fetch with Authorization: Bearer. Native EventSource does not support Authorization headers: use fetch-based streaming or a compatible SSE library. GET /events sends an initial full dashboard, then owner-only reservation events, public DASHBOARD_UPDATED resync hints and heartbeat. Fetch /dashboard on resync hints and after reconnect. Event IDs are connection-process hints, not a durable event log; Last-Event-ID does not replay history. Reconnect with exponential backoff and refresh access tokens as needed. Connections are closed on access expiry/account version changes; heartbeat rechecks account state. Single instance is required for complete real-time delivery. Durable queue state always resides in Oracle and survives restarts.

## Configuration and development
Required environment: ORACLE_URL, ORACLE_USERNAME, ORACLE_PASSWORD, JWT_SECRET (base64 of at least 32 secure random bytes). See .env.example. mvn -s maven-settings.xml test and package build with Java 21. Local and prod profiles exist; database/JWT secrets always come from the environment. No H2 is used.

| Property | Default |
|---|---|
| app.auth.registration-enabled | true |
| app.auth.access-token-expiration | 15m |
| app.auth.refresh-token-expiration | 7d |
| app.auth.minimum-password-length | 8 |
| app.queue.minimum-duration-minutes | 1 |
| app.queue.maximum-duration-minutes | 30 |
| app.queue.entry-grace-period | 120s |
| app.queue.scheduler-interval | 5s |
| app.queue.extension-minutes | 5 |
| app.queue.maximum-total-minutes | 60 |
| app.sse.heartbeat-interval | 15s |
| app.queue.reminder-before-end | 1m |
| app.cors.allowed-origins | empty, same-origin only |

Spring relaxed environment overrides are supported. CORS requires explicit comma-separated origins; wildcard origins are rejected. Set APP_BOOTSTRAP_ADMIN_USERNAME and APP_BOOTSTRAP_ADMIN_PASSWORD to bootstrap only when no ADMIN exists. No production password is hardcoded. Deployment provisions queueadmin with a server-generated password in the restricted .env. Read it securely on the server rather than printing it in Jenkins logs.

## Oracle tests
Unit tests exercise state transitions, validation and throttling. RUN_ORACLE_TESTS=true mvn -s maven-settings.xml verify starts an isolated ghcr.io/gvenzl/oracle-free:23-slim Testcontainers database, applies migrations and checks FIFO, ANY, same-user and cross-user concurrency, ownership, cancellation, deadline expiration, overtime, extension idempotency, preference priority, maintenance/override, usernames, token rotation, password changes and disabled accounts. Docker must be available. The integration database is temporary and never points at the deployment schema. OracleIntegrationTest is an older optional external-schema check controlled by ORACLE_TEST_URL/USERNAME/PASSWORD. Test results are reported only after execution.

## Deployment and Jenkins
Target: http://192.168.16.106:8081 ; Swagger: http://192.168.16.106:8081/swagger-ui/index.html ; health: http://192.168.16.106:8081/actuator/health . Containers: restroom-queue-api and restroom-queue-oracle. Compose project: restroom-queue. Dedicated schema: RESTROOM_QUEUE; service FREEPDB1; internal JDBC URL jdbc:oracle:thin:@//oracle:1521/FREEPDB1. Oracle has no published port and uses a persistent volume. Never run compose down -v. This is an internal HTTP development deployment: do not expose authentication publicly without TLS. Swagger is public for this internal deployment; restrict it at ingress before public access.

Deployment home: /var/lib/jenkins/apps/restroom-queue. .env has mode 600 inside a mode-700 directory. tools/deploy contains runtime Dockerfile, Compose, deployment and smoke scripts. compose.yml supports an existing external Oracle. Docker Hub returned 403; Oracle uses the publisher's GHCR image. No unrelated jobs/containers are modified.

Dedicated Jenkins jobs: restroom-queue-verify builds uploaded source and executes isolated Oracle tests; restroom-queue-deploy accepts an app.jar upload and deploys it; restroom-queue-api is environment diagnostics. Jenkinsfile provides the SCM-based compile/unit/Oracle/package/image/deploy/health stages when a source repository is configured. This workspace has no configured SCM remote, so the active jobs use explicit uploaded inputs. Secrets are generated on the server; Jenkins API credentials are used only during job management, not stored in repository files.

The deploy script retains the previous image reference, tags images by build number and restores the previous app image on failure. V2 is additive and compatible with the earlier auth-only image. No destructive schema rollback is attempted. For manual rollback, use the image in previous-image.txt with docker compose --no-build --no-deps api and preserve all volumes.


## Verified release — 2026-12-01
The queue release is deployed at the URLs above. Jenkins `restroom-queue-verify` completed SUCCESS: 23 Oracle Testcontainers integration tests and 10 unit tests passed (33 executed, zero failures/errors); one legacy external-schema test was skipped. Oracle migrations and Hibernate schema validation succeeded. Jenkins `restroom-queue-deploy` build 4 completed SUCCESS with image restroom-queue-api:4 and a real container healthcheck.

Live queue smoke passed: both room types, immediate reservation, FIFO waiting, owner checks, entry/exit, extension idempotency, preference change, promotion, dashboard, initial SSE. Live administrator smoke passed: administrator bootstrap, list/create users, USER forbidden from admin APIs, cleaning/availability, force-completion audit, deactivation and token rejection. The app container was restarted with a dedicated IN_USE test reservation: status and ticket survived and the reservation was then completed. Smoke reservations were cleaned. Swagger returned HTTP 200 and lists 24 paths; Actuator health returned UP.

Remaining operational limitations: internal HTTP only, single-instance in-memory SSE delivery with dashboard resynchronization, bounded per-process rate limiter, and uploaded-input Jenkins jobs until an SCM remote is configured. The declarative SCM Jenkinsfile is supplied but the current workspace has no remote repository. Testcontainers Ryuk is disabled on this server due to registry restrictions; the suite explicitly stops its isolated database. No destructive volume/schema rollback was performed.

## Unified Jenkins pipeline and resource check
The only active project job is now http://192.168.16.106:8080/job/restroom-queue-api/ . It performs source loading, environment/resource checks, compile, unit tests, isolated Oracle integration tests, packaging, Docker build/deploy, health/OpenAPI checks and final resource reporting. Its first unified run completed SUCCESS with all 33 executed tests passing. The old verify/deploy jobs are disabled in /job/restroom-queue-history/; historical build records were preserved.

Use **Build Now** on `restroom-queue-api` to build, test, package, deploy, and verify the frontend and backend from Git. The release job has no parameters. `tools/deploy/run-pipeline.ps1` triggers the same job with interactive Jenkins credentials.

Measured after the unified run: API ~420 MiB RAM, Oracle ~2.17 GiB RAM, host available RAM ~8062 MiB out of 15863 MiB, disk ~641 GiB free (27% used). A 5-second vmstat sample showed swap-in and swap-out both zero despite nearly-full historical swap allocation; CPU idle ranged 92–98%. These are point-in-time observations, not a future capacity guarantee. No unrelated containers/images/volumes were removed or restarted.

## Frontend service reference
See [Frontend API Integration Guide](docs/FRONTEND_API_GUIDE.md) for all request/response contracts, validation rules, examples, errors, lifecycle actions, SSE event payloads, token rotation and React integration notes. It is designed to be usable without calling the backend.

For the product meaning of each API, screen/action mapping, reservation lifecycle, queue fairness, maintenance and administrator workflows, see [Frontend Business Guide](docs/FRONTEND_BUSINESS_GUIDE.md). Read it alongside the technical frontend API reference.

## Git-based combined React + API release
Backend repository: http://192.168.16.102:3000/fa.ghasemi/looQ-api ; frontend repository: http://192.168.16.102:3000/h.sarlak/LooQ . Both main branches are checked out by the single restroom-queue-api Jenkins pipeline using Jenkins credential ID looq-git. No source archive is required anymore.

The pipeline runs npm ci and npm run build with VITE_USE_MOCK_API=false and VITE_API_BASE_URL=/api/v1. Generated frontend/dist files are copied to Spring Boot static resources before Maven packages the JAR. React and API therefore share http://192.168.16.106:8081 and one application container. React routes /, /signin, /signup, /tv and /panel/** forward to index.html; API, health, documentation and missing asset paths are not SPA fallback routes. APIs retain bearer authentication. Generated assets are ignored by Git and rebuilt for each release.

If Node is unavailable on the agent, build-frontend.sh installs a checksum-verified Node distribution only inside .build-tools in this job workspace. Nothing is installed system-wide. Frontend source remains owned by its separate repository. To release frontend changes, run the same Jenkins job after committing them to the frontend main branch.

Development CORS: the internal deployment explicitly allows http://localhost:3000, http://127.0.0.1:3000, http://localhost:5173 and http://127.0.0.1:5173. Override APP_CORS_ALLOWED_ORIGINS in the server deployment .env for a different allowlist. Vite proxy changeOrigin changes Host but may preserve the browser Origin, so backend CORS must allow that development origin as well. Unknown origins remain rejected. The packaged frontend on port 8081 is same-origin.

## Read-only database viewer and existing administrators
The database viewer is at http://192.168.16.106:8082/ . Sign in through the browser's Basic authentication prompt with an enabled LooQ ADMIN account. Existing fatemeh and hadis accounts were promoted to ADMIN without changing passwords or enabled state; both were enabled. Log in again to renew their sessions after the role change.

Viewer tables: sanitized users, restrooms, reservations and administrative audit, 100 rows per page. No SQL editor or modification API exists. Password hashes and refresh-token storage are excluded. Oracle account LOOQ_VIEWER has CREATE SESSION and SELECT only on four sanitized views. Its generated password stays in a restricted server-side env file. Views are also recorded in migration V3 for repeatable schema deployment. The viewer uses its own container looq-db-viewer with 384 MiB memory limit, 0.5 CPU limit and Java heap 128 MiB. Oracle still has no public port. This internal HTTP viewer must not be exposed publicly without TLS.

Database viewer provisioning is a separate manual maintenance task; it is not part of the release job. Provisioning targets only the two explicitly requested usernames and does not change passwords. CORS fix was verified live: localhost:3000 preflight 200; an actual login with deliberately invalid credentials reached authentication and returned INVALID_CREDENTIALS (401), with the correct allow-origin header; unknown Origin still returned 403. The viewer's four table pages passed authenticated checks, and anonymous access returned 401.

Administrator access tokens now last 8 hours (28800 seconds); ordinary USER tokens remain 15 minutes. Configure app.auth.admin-access-token-expiration or ADMIN_ACCESS_TOKEN_EXPIRATION. Both login and refresh issue the role-appropriate access token and return its lifetime in expiresIn. Existing access tokens retain their original expiry; sign in again to receive the new lifetime. This is access-token validity, not an idle timeout or an absolute refresh-session cutoff: refresh rotation remains available under its existing 7-day configuration. Deactivation and password changes still invalidate previously issued tokens.

## Optional turn-ready SMS
Migration V4 adds optional app_user.mobile_number and a durable sms_outbox. Public registration accepts optional mobileNumber (09 plus 9 digits); self/admin mobile-number replacement endpoints are documented in the frontend API guide. Existing users keep null numbers and receive no SMS until a number is supplied. Queue allocation writes an outbox row atomically on READY; rollback removes it. A separate scheduled dispatcher sends only committed, still-valid READY events, without blocking queue locks. Account enablement, deadline and READY version are checked before sending. Scheduling pool size is four so gateway I/O does not monopolize the queue expiry/heartbeat scheduler.

app.sms.enabled defaults false in tests/local startup; the internal Compose deployment explicitly enables it. APP_SMS_ENABLED can disable the integration. APP_SMS_ENDPOINT defaults to http://192.168.16.102:8001/sms-gateway-api/resources/messenger/send . Other configurable keys: app.sms.priority (5), ttl (3), message-type (NOTIFICATION), poll-interval (2s). Internal outbox IDs are deterministic per reservation READY version and are used for logs only; messageId is omitted from the gateway request. No supplied example mobile number is used as a fallback. Destination numbers are masked in request logs; serialized request bodies include message text. Authorization headers are not logged.

Outbox statuses: PENDING, SENDING, ACCEPTED (HTTP 2xx with sendingStatus=SUCCESS, not delivered), FAILED, UNKNOWN (ambiguous network outcome; no automatic retry), EXPIRED, SKIPPED. SENDING rows older than a minute become UNKNOWN after interruption. Exact-once handset delivery cannot be guaranteed without a gateway idempotency/delivery contract. No automatic ambiguous retry is attempted. No automatic history purge runs; SMS records are retained. The read-only database viewer excludes SMS secrets/phone snapshots. Oracle integration tests use a local stub gateway and never send SMS to real numbers.

Gateway authorization requires `Authorization: Bearer <token>`; an unprefixed token returned HTTP 401. The release pipeline uses Jenkins credential `looq-sms-gateway` to set SMS_GATEWAY_AUTH_HEADER_NAME=Authorization, SMS_GATEWAY_AUTH_HEADER_VALUE (the complete Bearer header) and APP_SMS_ENABLED=true in the restricted server .env. Never commit the token. These values are passed into the application container; local application properties use app.sms.auth-header-name/value. Testcontainers uses a local fake gateway and test-only header. A gateway success means provider acceptance, not proof of handset receipt.

Frontend implementation handoff for optional registration/profile/admin mobile fields: [Frontend Mobile & SMS Changes](docs/FRONTEND_MOBILE_SMS_CHANGES.md). Includes exact APIs, validation, response mapping, cache updates, partial-save behavior, mock updates and acceptance criteria.

## Oracle Database Actions on port 8082
The official Oracle ORDS / Database Actions 26.3.2 panel now replaces the custom viewer at http://192.168.16.106:8082/ . Root redirects to /ords/sql-developer . Database account FATEMEH (URL/schema alias fatemeh) uses the password supplied by the operator in Jenkins credential looq-ords-editor; it is separate from application account fatemeh and its password is not stored in Git.

Container looq-ords has 1 GiB RAM / 1 CPU limits and a 512 MiB Java heap; measured memory was ~568 MiB. Oracle's registry download stalled, so Oracle's official HTTPS ORDS distribution was packaged on the cached Java 21 runtime as looq-ords-official:distribution. This runs the actual Oracle Database Actions product, not the earlier custom viewer. The distribution checksum is recorded on the server. Persistent config, encrypted pool wallet and installer logs are under /var/lib/jenkins/apps/restroom-queue/ords with restricted filesystem permissions. No Oracle database replacement or application container restart was needed.

FATEMEH can SELECT/UPDATE its USERS, RESTROOMS and RESERVATIONS views backed by the application's sanitized views. AUDIT_HISTORY is SELECT-only. No password-hash/refresh-token table access, DBA role, DDL, INSERT or DELETE privileges were granted. Use SQL Worksheet to query/edit with UPDATE; direct database editing bypasses application workflow rules, so reservation and occupancy changes should normally use the application's administrative APIs. UPDATE permissions were verified with zero rows changed. Direct raw APP_USER access, password_hash projection and audit editing were also confirmed denied.

The panel was first tested on loopback port 18082, including authenticated reads and UPDATE permissions, then switched to 8082. The old looq-db-viewer container is stopped but retained for rollback. Health of the main app remained UP. Setup scripts are tools/ords/setup.sh and tools/ords/install.sh; provisioning is a separate manual maintenance task and is not run by the release job. HTTP is for this internal deployment only; use TLS before public access.
