# Configuration guide

Shared application defaults live in `src/main/resources/application.yml`. Settings
are grouped by responsibility: database, authentication, queue, browser access,
notifications and operational endpoints. Change an environment override instead
of copying the defaults into another profile.

## Which file should I use?

| File | Purpose |
| --- | --- |
| `src/main/resources/application.yml` | Shared application defaults for every profile |
| `application-local.yml` | Local logging overrides; select with `SPRING_PROFILES_ACTIVE=local` |
| `application-prod.yml` | Production error-response overrides; select with `SPRING_PROFILES_ACTIVE=prod` |
| `application-default.yml` | Optional overrides when no profile is selected; currently empty |
| `.env.example` | Template containing environment variable names, without secrets |
| `.env` | Private Docker Compose inputs; ignored by Git |
| `compose.yml` | API container connected to an existing Oracle instance |
| `docker-compose.yml` | Legacy equivalent of `compose.yml`; use `compose.yml` for new commands |
| `tools/deploy/server-compose.yml` | Managed server stack: Oracle, persistent storage and API |
| `Jenkinsfile` | Build, test, deploy and smoke-check stages |

Spring Boot reads environment variables and profile overrides ahead of shared YAML
defaults. Docker Compose reads `.env` for interpolation and passes only the entries
listed in its `environment` section into a container. A direct `java -jar` run does
not automatically read `.env`; export the required variables first.

## Required settings

| Environment variable | Purpose |
| --- | --- |
| `ORACLE_URL` | JDBC URL, for example `jdbc:oracle:thin:@//localhost:1521/FREEPDB1` |
| `ORACLE_USERNAME` | Application schema username |
| `ORACLE_PASSWORD` | Application schema password |
| `JWT_SECRET` | Base64-encoded signing key with at least 32 random bytes |

The managed server stack supplies its own internal JDBC URL and schema name. It
also needs `ORACLE_ADMIN_PASSWORD` and `BOOTSTRAP_ADMIN_PASSWORD`; the deployment
script generates these on first deployment and preserves the private server `.env`.
Do not replace an existing database password simply by changing the template.

## Common overrides

| Environment variable | Default | Purpose |
| --- | --- | --- |
| `PORT` | `8081` | Direct application listen port; keep container port aligned with Compose mappings |
| `REGISTRATION_ENABLED` | `true` | Enable public self-registration |
| `ADMIN_ACCESS_TOKEN_EXPIRATION` | `8h` | Administrator token validity; not an idle timeout |
| `APP_CORS_ALLOWED_ORIGINS` | empty | Comma-separated explicit browser origins; empty allows same-origin access |
| `APP_BOOTSTRAP_ADMIN_USERNAME` | unset | Optional first administrator, created only when no ADMIN exists |
| `APP_BOOTSTRAP_ADMIN_PASSWORD` | unset | Password for the optional first administrator |
| `APP_SMS_ENABLED` | `false` | Enable turn notification delivery |

Server Compose retains its explicit development CORS allowlist and bootstrap
username. The Jenkins deployment enables SMS when the gateway credential is
available. Those deployment overrides take precedence over shared defaults.

## Authentication and queue defaults

| Application property | Default | Purpose |
| --- | --- | --- |
| `app.auth.access-token-expiration` | `15m` | Ordinary user access-token lifetime |
| `app.auth.refresh-token-expiration` | `7d` | Refresh-token lifetime |
| `app.auth.minimum-password-length` | `8` | Minimum accepted password length |
| `app.queue.minimum-duration-minutes` | `1` | Minimum reservation estimate |
| `app.queue.maximum-duration-minutes` | `30` | Maximum initial estimate |
| `app.queue.extension-minutes` | `5` | Time added by an extension |
| `app.queue.maximum-total-minutes` | `60` | Maximum estimate after extensions |
| `app.queue.entry-grace-period` | `120s` | Time to enter after a reservation becomes READY |
| `app.queue.reminder-before-end` | `1m` | Lead time for the ending-soon event |
| `app.queue.scheduler-interval` | `5s` | Queue expiration and event polling interval |
| `app.sse.heartbeat-interval` | `15s` | SSE heartbeat interval |

Durations accept suffixes such as `s`, `m`, `h` and `d`. Spring relaxed binding
allows advanced overrides such as `APP_AUTH_ACCESSTOKENEXPIRATION=20m` and
`APP_QUEUE_ENTRYGRACEPERIOD=90s`. When using Compose, add an advanced override to
the API service's `environment` mapping as well; putting it only in `.env` does
not forward it to the application.

## SMS gateway

The shared endpoint is
`http://192.168.16.102:8001/sms-gateway-api/resources/messenger/send`.

| Application property | Default |
| --- | --- |
| `app.sms.enabled` | `false` |
| `app.sms.message-type` | `NOTIFICATION` |
| `app.sms.priority` | `5` |
| `app.sms.ttl` | `3` |
| `app.sms.poll-interval` | `2s` |
| `app.sms.auth-header-name` | `Authorization` |
| `app.sms.auth-header-value` | empty |

Compose maps `SMS_GATEWAY_AUTH_HEADER_NAME` and `SMS_GATEWAY_AUTH_HEADER_VALUE`
into `APP_SMS_AUTH_HEADER_NAME` and `APP_SMS_AUTH_HEADER_VALUE`. The credential
value must contain the complete header, including `Bearer ` when required.
For a direct application run, use the `APP_SMS_AUTH_HEADER_*` names instead.
The server endpoint can be overridden with `APP_SMS_ENDPOINT`. Compose pins the
message type to `NOTIFICATION`; change its mapping explicitly if that must change.

## Remote Java debugging

The managed server Compose file supports JDWP on container port `5005`.
Debugging is disabled by default; the published port defaults to loopback.
To enable debugging through an SSH tunnel, set these values in
the private server `.env` and recreate only the API container:

```dotenv
JAVA_DEBUG_BIND_ADDRESS=127.0.0.1
JAVA_DEBUG_PORT=5005
JAVA_TOOL_OPTIONS=-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=*:5005
```

Open a tunnel from your workstation (use your server SSH account):

```sh
ssh -N -L 5005:127.0.0.1:5005 backoffice@192.168.16.106
```

In IntelliJ IDEA, add a **Remote JVM Debug** configuration: attach via socket to
host `localhost`, port `5005`, using Java 21 and backend sources matching the
deployed build. `suspend=n` allows normal startup without an attached debugger.
Use breakpoints that suspend only the current thread when possible: suspending
all threads also pauses request handling, queue scheduling and health checks.

JDWP has no application login or encryption; keep the loopback binding and use
the SSH tunnel. To disable it, clear
`JAVA_TOOL_OPTIONS`, restore `JAVA_DEBUG_BIND_ADDRESS=127.0.0.1`, and recreate the
API container. The private `.env` settings survive subsequent Jenkins releases.

## Verification

```sh
mvn -s maven-settings.xml spotless:check test
# Requires Docker; uses a separate disposable Oracle test database.
RUN_ORACLE_TESTS=true mvn -s maven-settings.xml -Dtest=QueueOracleTest test
# Validate Compose structure without printing resolved secrets.
docker compose -f compose.yml config --quiet
docker compose -f tools/deploy/server-compose.yml config --quiet
```

Formatting currently excludes the SMS implementation and its test to preserve
pre-existing local edits. All other Java sources use Google Java Format through
`mvn -s maven-settings.xml spotless:apply`.

Database migrations remain managed by Flyway. Schema validation, disabled Flyway
cleaning and persistent Oracle storage are unchanged by this configuration cleanup.
