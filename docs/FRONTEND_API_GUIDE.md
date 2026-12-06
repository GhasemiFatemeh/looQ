# Frontend API Integration Guide

First-name response additions (2026-12-06): `QueueEntry.firstName` contains the user's `APP_USER.FIRST_NAME`; `RoomView.occupantFirstName` contains the first name only for an OCCUPIED room with an IN_USE reservation, otherwise null. These fields apply to dashboard, restroom endpoints and the initial SSE dashboard. See [frontend changes](FRONTEND_FIRST_NAME_CHANGES.md) for UI handling; older examples below omit these additive fields.

Contract reviewed against the current backend source on 2026-12-01. Examples contain fictional data, not credentials. This is a standalone reference for implementing frontend models and mocks without calling the services.

## 1. Connection and conventions

| Item | Value |
|---|---|
| API base | `http://192.168.16.106:8081/api/v1` |
| Swagger | `http://192.168.16.106:8081/swagger-ui/index.html` |
| OpenAPI | `http://192.168.16.106:8081/v3/api-docs` |
| Health | `http://192.168.16.106:8081/actuator/health` |
| JSON request header | `Content-Type: application/json` |
| Protected request header | `Authorization: Bearer <accessToken>` |

The current deployment is internal HTTP. Use HTTPS for public/production authentication. No authentication cookies are used. Never put tokens in URLs. No endpoint currently has pagination, sorting or documented query parameters.

User and reservation IDs are UUID strings. Restroom IDs are numbers: initially 1 = IRANIAN and 2 = WESTERN; use server-supplied IDs rather than array indexes. Ticket numbers such as RQ-1042 are display labels, not reservation IDs.

Reservation/dashboard/event timestamps are ISO-8601 UTC strings, possibly with fractional seconds. Durations ending in Seconds are seconds; request durations ending in Minutes are minutes. Authentication/user response keys are **UPPERCASE**; reservation/dashboard keys are **camelCase**. Property names are case-sensitive. Request keys use camelCase throughout.

Treat missing nullable response fields like null. A successful empty body is not `{}` and must not be passed unconditionally to `response.json()`.

### Defaults and enums

| Setting | Default |
|---|---|
| Access token lifetime | 900 seconds |
| Refresh token lifetime | 7 days |
| Password minimum | 8 characters, configurable |
| Password maximum | 72 characters AND 72 UTF-8 bytes |
| Initial reservation duration | Integer, 1–30 minutes inclusive |
| Extension increment | 5 minutes |
| Maximum total estimated duration | 60 minutes |
| READY entry grace | 120 seconds; use returned expiresAt |
| Expiration/overtime scheduler | Every 5 seconds |
| Ending-soon reminder | 1 minute before estimated end |
| SSE heartbeat | Every 15 seconds |
| Data retention | No automatic deletion |

There is no public runtime-settings endpoint. Deployment overrides can change these defaults; returned timestamps and business errors remain authoritative.

| Enum | Values |
|---|---|
| Role | USER, ADMIN |
| Restroom type | IRANIAN, WESTERN |
| Preference | IRANIAN, WESTERN, ANY |
| Restroom status | AVAILABLE, RESERVED, OCCUPIED, CLEANING, OUT_OF_SERVICE |
| Reservation status | WAITING, READY, IN_USE, COMPLETED, CANCELED, EXPIRED |

All enum strings are uppercase. ANY is a preference, never an actual restroom type.

## 2. Endpoint index

Paths below are relative to `/api/v1`. Owner access also applies to administrators using ordinary reservation endpoints; ADMIN does not bypass ownership checks.

| Method | Path | Access | Success |
|---|---|---|---|
| POST | /auth/register | Public | 201 User |
| POST | /auth/login | Public | 200 TokenPair |
| POST | /auth/refresh | Refresh secret | 200 TokenPair |
| POST | /auth/logout | Authenticated | 204 empty |
| GET | /auth/me | Authenticated | 200 User |
| PUT | /auth/change-password | Authenticated | 204 empty |
| GET | /restrooms | Authenticated | 200 RoomView[] |
| GET | /restrooms/{id} | Authenticated | 200 RoomView |
| GET | /restrooms/{id}/queue | Authenticated | 200 QueueEntry[] |
| GET | /dashboard | Authenticated | 200 Dashboard |
| POST | /reservations | Authenticated | 201 ReservationView |
| GET | /reservations/me/active | Authenticated | 200 ReservationView or empty body |
| GET | /reservations/{id} | Owner | 200 ReservationView |
| POST | /reservations/{id}/start | Owner | 200 ReservationView |
| POST | /reservations/{id}/complete | Owner | 200 ReservationView |
| POST | /reservations/{id}/cancel | Owner | 200 ReservationView |
| POST | /reservations/{id}/extend | Owner | 200 ExtensionResult |
| PATCH | /reservations/{id}/preference | Owner | 200 ReservationView |
| GET | /events | Authenticated | 200 SSE stream |
| GET | /admin/users | ADMIN | 200 AdminUser[] |
| POST | /admin/users | ADMIN | 201 User |
| PATCH | /admin/users/{id} | ADMIN | 200 User |
| PUT | /admin/users/{id}/disable | ADMIN | 200 User |
| PATCH | /admin/restrooms/{id}/status | ADMIN | 200 empty |
| POST | /admin/reservations/{id}/force-complete | ADMIN | 200 ReservationView |

## 3. Shared response models

The named models in the endpoint descriptions below refer to these complete contracts. Examples in later sections marked as changes/fragments illustrate values; they do not replace the full model.

### User

Returned by register, me, admin create, admin patch and admin disable:

```json
{
  "ID": "11111111-1111-4111-8111-111111111111",
  "FIRST_NAME": "Sara",
  "LAST_NAME": "Ahmadi",
  "USERNAME": "sara.ahmadi",
  "EMAIL": "sara@example.com",
  "ROLE": "USER",
  "ENABLED": 1
}
```

| Field | Type | Meaning |
|---|---|---|
| ID | UUID string | User identifier |
| FIRST_NAME, LAST_NAME | string | Public name fields |
| USERNAME | string | Normalized lowercase username |
| EMAIL | string or null | Optional email |
| ROLE | USER or ADMIN | Discover frontend permissions using /auth/me; JWT has no role claim |
| ENABLED | number: 0 or 1 | Numeric response; admin requests use booleans |

**AdminUser** is User plus CREATED_AT and UPDATED_AT, returned only by the admin list. These two fields currently come from raw JDBC timestamp values, not the explicit Instant DTO used for reservations. Their wire representation is not guaranteed by a typed DTO. Treat them as opaque optional metadata rather than depending on a date format until the backend standardizes them. All other fields have the types above. No user response contains passwords or hashes.

### TokenPair

```json
{
  "accessToken": "<JWT_ACCESS_TOKEN>",
  "refreshToken": "<OPAQUE_REFRESH_TOKEN>",
  "tokenType": "Bearer",
  "expiresIn": 900
}
```

All four fields are required; expiresIn is a number in seconds. Refresh tokens are opaque strings, not JWTs. Neither token is a user profile. The JWT subject identifies the user; retrieve display information/role from /auth/me.

### ReservationView

```json
{
  "id": "22222222-2222-4222-8222-222222222222",
  "ticketNumber": "RQ-1042",
  "userId": "11111111-1111-4111-8111-111111111111",
  "restroomId": 1,
  "restroomPreference": "IRANIAN",
  "status": "READY",
  "queueSequence": 1042,
  "estimatedDurationMinutes": 5,
  "createdAt": "2026-12-01T10:00:00Z",
  "readyAt": "2026-12-01T10:00:00Z",
  "expiresAt": "2026-12-01T10:02:00Z",
  "startedAt": null,
  "estimatedEndAt": null,
  "completedAt": null,
  "canceledAt": null,
  "actualDurationSeconds": null,
  "version": 1
}
```

| Field | Type | Meaning |
|---|---|---|
| id | UUID string | Reservation path ID; never substitute ticketNumber |
| ticketNumber | string | Display label |
| userId | UUID string | Owner; not exposed in public queues |
| restroomId | number or null | Assigned room |
| restroomPreference | preference enum | May remain ANY after a particular room is assigned |
| status | reservation status enum | Authoritative lifecycle state |
| queueSequence | number | Global FIFO order; gaps are normal |
| estimatedDurationMinutes | integer | Current total estimated duration including extensions |
| createdAt | UTC string | Creation time |
| readyAt | UTC string or null | Current turn-ready time |
| expiresAt | UTC string or null | Entry deadline, not usage deadline |
| startedAt | UTC string or null | Confirmed entry time |
| estimatedEndAt | UTC string or null | Usage estimate, calculated only after entry |
| completedAt | UTC string or null | Confirmed exit time |
| canceledAt | UTC string or null | Cancellation time |
| actualDurationSeconds | number or null | Duration from entry to completion |
| version | number | Server revision; informational, not an If-Match request token |

| State | Expected data/actions |
|---|---|
| WAITING | Initially no room or entry/usage timestamps; cancel or change preference |
| READY | restroomId, readyAt and expiresAt populated; start before deadline or cancel |
| IN_USE | startedAt and estimatedEndAt populated; complete or extend, including overtime |
| COMPLETED | completedAt and actualDurationSeconds populated; terminal |
| CANCELED | canceledAt populated; terminal |
| EXPIRED | Prior room/READY timestamps retained; no expiredAt field; terminal |

Terminal records can retain room IDs and historical timestamps. This does not mean they still occupy the room. Maintenance can requeue READY as WAITING, clearing restroomId/readyAt/expiresAt while preserving queue priority; immediate reallocation can make it READY again. Revisions and sequences need not be consecutive.

### ExtensionResult

```json
{
  "estimatedDurationMinutes": 10,
  "estimatedEndAt": "2026-12-01T10:10:30Z"
}
```

Only these two fields are returned. Refetch reservation/dashboard for the complete current record/version.

### QueueEntry

```json
{
  "ticketNumber": "RQ-1043",
  "restroomPreference": "ANY",
  "queuePosition": 1,
  "estimatedWaitingSeconds": 270,
  "waitingTimeUncertain": false
}
```

Types: ticketNumber string; restroomPreference enum; queuePosition number; estimatedWaitingSeconds number or null; waitingTimeUncertain boolean.

Positions are **global among WAITING tickets**, not renumbered per-room. READY/IN_USE are excluded. Entries contain no username, user ID, reservation UUID or history. Find the current user's queue entry by matching activeReservation.ticketNumber. ANY can appear in both room displays but remains one reservation: use dashboard.queueEntries.length for the global waiting count, not the sum of room counts.

### RoomView

```json
{
  "restroomId": 1,
  "name": "Iranian restroom",
  "restroomType": "IRANIAN",
  "restroomStatus": "OCCUPIED",
  "estimatedEndAt": "2026-12-01T10:05:00Z",
  "remainingSeconds": 240,
  "overtime": false,
  "overtimeSeconds": 0,
  "waitingCount": 1,
  "estimatedWaitingSeconds": 660,
  "waitingTimeUncertain": false,
  "queueEntries": [
    {
      "ticketNumber": "RQ-1043",
      "restroomPreference": "IRANIAN",
      "queuePosition": 1,
      "estimatedWaitingSeconds": 240,
      "waitingTimeUncertain": false
    }
  ]
}
```

| Field | Type | Meaning |
|---|---|---|
| restroomId | number | Room ID |
| name | string | Display label |
| restroomType | type enum | IRANIAN or WESTERN |
| restroomStatus | restroom status enum | Current allocation/physical state |
| estimatedEndAt | UTC string or null | Current confirmed usage estimate; null for RESERVED |
| remainingSeconds | number | Current usage remaining, clamped to zero |
| overtime | boolean | Occupancy reached/passed its estimate |
| overtimeSeconds | number | Overtime elapsed, otherwise zero |
| waitingCount | number | Compatible WAITING tickets including ANY |
| estimatedWaitingSeconds | number or null | Wait for a hypothetical new specific-preference ticket after the existing queue |
| waitingTimeUncertain | boolean | That hypothetical estimate is unknown |
| queueEntries | QueueEntry[] | Compatible waiting queue; [] when empty |

Zero remainingSeconds does not mean AVAILABLE. RESERVED has no usage end estimate yet, so it can also have null estimatedEndAt and zero remainingSeconds. Overtime remains OCCUPIED until explicit exit/verified admin action. The example's 660-second hypothetical wait includes 240 seconds current occupancy, a 300-second queued usage and a conservative 120-second future entry delay.

### Dashboard

Complete idle example:

```json
{
  "serverTime": "2026-12-01T10:00:00Z",
  "restrooms": [
    {
      "restroomId": 1,
      "name": "Iranian restroom",
      "restroomType": "IRANIAN",
      "restroomStatus": "AVAILABLE",
      "estimatedEndAt": null,
      "remainingSeconds": 0,
      "overtime": false,
      "overtimeSeconds": 0,
      "waitingCount": 0,
      "estimatedWaitingSeconds": 0,
      "waitingTimeUncertain": false,
      "queueEntries": []
    },
    {
      "restroomId": 2,
      "name": "Western restroom",
      "restroomType": "WESTERN",
      "restroomStatus": "AVAILABLE",
      "estimatedEndAt": null,
      "remainingSeconds": 0,
      "overtime": false,
      "overtimeSeconds": 0,
      "waitingCount": 0,
      "estimatedWaitingSeconds": 0,
      "waitingTimeUncertain": false,
      "queueEntries": []
    }
  ],
  "queueEntries": [],
  "activeReservation": null,
  "estimatedWaitingSeconds": { "IRANIAN": 0, "WESTERN": 0, "ANY": 0 },
  "waitingTimeUncertain": false
}
```

serverTime is a UTC string; restrooms is RoomView[]; queueEntries is the global QueueEntry[] counting each ticket once; activeReservation is the authenticated user's ReservationView or null. Each estimate-map value is a number or null. Top-level uncertainty aggregates unknown room/queue estimates, so it can be true even when ANY has a known alternate room.

Unknown estimate fragment (not a complete dashboard):

```json
{
  "estimatedWaitingSeconds": { "IRANIAN": null, "WESTERN": 120, "ANY": 120 },
  "waitingTimeUncertain": true
}
```

Render null as unknown, never as zero. Simulation includes remaining entry grace for READY tickets and configured entry grace between future tickets. It simulates ANY once across both rooms and treats overtime/maintenance timelines as unknown.

## 4. Authentication endpoints

### POST /auth/register

Public JSON request:

```json
{
  "firstName": "Sara",
  "lastName": "Ahmadi",
  "username": "Sara.Ahmadi",
  "password": "ExamplePass123!",
  "confirmPassword": "ExamplePass123!",
  "email": "sara@example.com"
}
```

| Input | Rules |
|---|---|
| firstName, lastName | Required nonblank strings, max 100 characters each |
| username | Required, regex `[A-Za-z0-9_.-]{1,64}` |
| password | Required nonblank, minimum 8 by default, maximum 72 characters and 72 UTF-8 bytes |
| confirmPassword | Required nonblank, must exactly match password |
| email | Optional valid email, max 254; omit or use null when absent |

Success: **201 User**, with USER role, ENABLED=1 and normalized USERNAME `sara.ahmadi`. No tokens are returned; login separately. Do not send role/enabled fields. Public registration cannot create an administrator. Registration rejects surrounding spaces in usernames; login accepts trimmed input.

Errors: 400 validation/PASSWORD_MISMATCH/INVALID_PASSWORD; 409 USERNAME_ALREADY_EXISTS, including case variants; 403 REGISTRATION_DISABLED; 429 rate limit.

### POST /auth/login

Public; both strings required/nonblank:

```json
{ "username": "sara.ahmadi", "password": "ExamplePass123!" }
```

Success: **200 TokenPair**. Username is trimmed and compared case-insensitively; password is exact. Errors: 400 validation; 401 INVALID_CREDENTIALS; 403 ACCOUNT_DISABLED; 429 rate limit. Then fetch /auth/me and /dashboard and connect SSE.

### POST /auth/refresh

Public; no bearer token required. Omit an expired Authorization header:

```json
{ "refreshToken": "<CURRENT_REFRESH_TOKEN>" }
```

Success: **200 new TokenPair**. Submitted refresh token is consumed. Replace both stored tokens atomically. Use a single shared refresh promise/lock across concurrent API requests: only one request can consume a token. Never retry a consumed secret.

Errors: 400 validation; 401 INVALID_REFRESH_TOKEN for unknown/revoked/consumed secrets; 401 REFRESH_TOKEN_EXPIRED; 403 ACCOUNT_DISABLED. Cleanup can remove an expired secret, causing INVALID_REFRESH_TOKEN instead. Clear session and show login when refresh fails.

### POST /auth/logout

Authenticated, no body. Success: **204 empty**. Revokes all refresh tokens for the current account, not only this browser. Clear local tokens, private cached state and SSE connections.

Existing access tokens remain usable until expiry unless invalidated by account/password changes. Client logout must stop using them immediately. Logout does not cancel reservations or release occupied rooms.

### GET /auth/me

Authenticated; no inputs. Success: **200 User**. Use ROLE for navigation. Disabled accounts generally receive a bearer rejection before reaching this endpoint; do not expect an ACCOUNT_DISABLED JSON code here.

### PUT /auth/change-password

Authenticated:

```json
{
  "currentPassword": "ExamplePass123!",
  "password": "NewExamplePass456!",
  "confirmPassword": "NewExamplePass456!"
}
```

All strings required. New password follows registration length/byte rules. Success: **204 empty**. Invalidates existing access tokens and all refresh tokens. Clear session and log in again; no replacement tokens are returned. Errors: 400 INVALID_PASSWORD for incorrect current password/invalid new password, PASSWORD_MISMATCH or generic validation.

## 5. Restrooms and dashboard endpoints

All require authentication. No body/query parameters.

### GET /restrooms

Success: **200 bare RoomView[]**, initially the two rooms. Empty queues are []. No data/items wrapper. Full element example in section 3.

### GET /restrooms/{id}

id is numeric, e.g. /restrooms/1. Success: **200 RoomView**. Error: 404 RESTROOM_NOT_FOUND. Includes public compatible tickets, not another user's private reservation.

### GET /restrooms/{id}/queue

id is numeric. Success: **200 QueueEntry[]**; example:

```json
[
  { "ticketNumber": "RQ-1043", "restroomPreference": "ANY", "queuePosition": 1, "estimatedWaitingSeconds": 270, "waitingTimeUncertain": false }
]
```

No tickets: []. Error: 404 RESTROOM_NOT_FOUND. ANY can also appear in the other room's list; positions stay global.

### GET /dashboard

Success: **200 Dashboard**, complete example in section 3. Prefer this single endpoint for page initialization/resynchronization instead of combining several potentially different snapshots. It includes own active reservation and public ticket queues.

Use serverTime for clock-skew correction. Update countdowns locally; the backend does not push a new remainingSeconds every second. Never auto-complete when a timer reaches zero.

## 6. Reservation endpoints

All id path parameters in this section are reservation UUIDs. Ordinary details/mutations are owner-only, even for an administrator. Common errors: 403 RESERVATION_ACCESS_DENIED for another owner's UUID; 404 RESERVATION_NOT_FOUND for an unknown/removed UUID.

### POST /reservations

Authenticated request:

```json
{ "restroomPreference": "ANY", "estimatedDurationMinutes": 5 }
```

Both fields required: preference enum and integer duration, currently 1–30. Do not send userId, roomId, status or ticket number.

Success: **201 full ReservationView**. Immediately eligible allocation returns READY with room/deadline fields, as in section 3. Otherwise returns WAITING with restroomId/readyAt/expiresAt/startedAt/estimatedEndAt null and initial version 0.

Only one WAITING/READY/IN_USE reservation per user is allowed across both rooms. Creation has no idempotency key. After a timeout, query own active reservation before retrying.

Errors: 400 INVALID_DURATION/validation; 409 ACTIVE_RESERVATION_ALREADY_EXISTS; 409 RESTROOM_OUT_OF_SERVICE if the specific room is under maintenance or neither room accepts ANY. Occupied/reserved rooms still accept waiting tickets.

### GET /reservations/me/active

Authenticated, no inputs. Success: **200 full own active ReservationView**. No active reservation currently returns **200 with an empty body**, not guaranteed literal JSON null. Normalize empty to null. Dashboard explicitly uses activeReservation:null.

### GET /reservations/{id}

No body. Success: **200 full ReservationView**, including terminal states while retained. Common ownership/404 errors apply.

### POST /reservations/{id}/start

No body. Valid only for READY before expiresAt. Success: **200 full ReservationView** with IN_USE, startedAt at entry confirmation, estimatedEndAt = startedAt + estimatedDurationMinutes, and incremented version. Prior readyAt/expiresAt remain historical. Room becomes OCCUPIED.

Illustrative changed fields (response still contains every ReservationView field):

```json
{ "status": "IN_USE", "startedAt": "2026-12-01T10:00:30Z", "estimatedEndAt": "2026-12-01T10:05:30Z", "version": 2 }
```

Errors: 409 RESERVATION_EXPIRED if still READY past deadline; 409 INVALID_RESERVATION_STATE if already expired/started/in another state. Resync for either. Start is not idempotent; a repeat after success returns 409.

### POST /reservations/{id}/complete

No body. Valid only for IN_USE, including overtime. Success: **200 full ReservationView** with COMPLETED, completedAt and actualDurationSeconds. Estimated end/duration remain historical. Releases room and promotes the next eligible ticket atomically.

Illustrative changed fields after entry at 10:00:30 and exit at 10:03:00:

```json
{ "status": "COMPLETED", "completedAt": "2026-12-01T10:03:00Z", "actualDurationSeconds": 150, "version": 3 }
```

Error: 409 INVALID_RESERVATION_STATE on duplicate completion/non-IN_USE. A duplicate cannot release a room assigned to someone else.

### POST /reservations/{id}/cancel

No body. Valid for WAITING/READY only. Success: **200 full ReservationView** with CANCELED, canceledAt and incremented version. READY cancellation releases its room and triggers allocation. Historical room/READY fields can remain. Error: 409 INVALID_RESERVATION_STATE for IN_USE/terminal. Use complete to confirm exit from IN_USE.

### POST /reservations/{id}/extend

No body. Required header:

```http
Idempotency-Key: 58fa75c2-9b46-4e31-b888-80f353baf829
```

Nonblank string, max 128 characters. Generate one key per intentional extension; reuse it for retries of that action. A new action needs a new key. Keys are scoped to a reservation.

Success: **200 ExtensionResult**, e.g.:

```json
{ "estimatedDurationMinutes": 10, "estimatedEndAt": "2026-12-01T10:10:30Z" }
```

Adds the configured increment (5 minutes) to total duration and the prior estimatedEndAt. While overtime, the new end can still be in the past: it is not calculated from now. There is no client increment/body parameter.

Successful-key replay returns the original saved result without another extension, even if later extensions changed the current record. It can replay after completion while retained. Do not overwrite newer whole state with an old cached result; resync.

Errors: 400 missing/blank/too-long header; 409 INVALID_RESERVATION_STATE for a new key outside IN_USE; 409 EXTENSION_LIMIT_EXCEEDED above maximum total. The limit never ends occupancy.

### PATCH /reservations/{id}/preference

Only WAITING:

```json
{ "restroomPreference": "WESTERN" }
```

Required preference enum. Success: **200 full ReservationView** with new preference and queueSequence at the tail. Even the same preference moves it to the tail. Immediate compatible allocation can return READY. Errors: 400 validation; 409 INVALID_RESERVATION_STATE outside WAITING; 409 RESTROOM_OUT_OF_SERVICE when the preference has no eligible room accepting reservations.

### UI state/action matrix

| Current state | Actions to offer |
|---|---|
| None | Create reservation |
| WAITING | Cancel, change preference |
| READY | Confirm entry before deadline, cancel |
| IN_USE | Confirm exit, extend within limits |
| COMPLETED/CANCELED/EXPIRED | Create a new reservation; old record cannot reactivate |

Maintenance alone can move READY back to WAITING while preserving priority. At the displayed deadline, disable entry locally and resync; scheduled state may lag by several seconds. Never infer physical availability from a timer alone.

## 7. Administrator endpoints

Require enabled ADMIN. A valid USER token receives 403 ACCESS_DENIED. Request booleans are true/false, but User.ENABLED is numeric 1/0.

### GET /admin/users

No inputs. Success: **200 bare AdminUser[]**, ordered by creation time, including disabled users. No pagination/search. AdminUser is the full User model plus raw JDBC CREATED_AT/UPDATED_AT metadata with the caveat in section 3. Empty result is []. No passwords/hashes are returned.

### POST /admin/users

```json
{
  "firstName": "Reza",
  "lastName": "Karimi",
  "username": "reza.karimi",
  "password": "ExamplePass123!",
  "email": null,
  "role": "USER",
  "enabled": true
}
```

Name/username/password/email rules are registration rules. No confirmPassword is required in this contract. role is required, USER or ADMIN. Send enabled explicitly: omission defaults to **false** because the request field is a primitive boolean. Public registration, in contrast, always enables the account.

Success: **201 User**. Errors: 400 validation/INVALID_PASSWORD; 409 USERNAME_ALREADY_EXISTS; 403 ACCESS_DENIED.

### PATCH /admin/users/{id}

id is user UUID. Supported partial fields:

```json
{ "enabled": false, "firstName": "Reza", "lastName": "Karimi" }
```

All optional. enabled must be boolean when supplied; names 1–100 characters. Omitted/null fields remain unchanged; {} is a no-op returning current User. Does not change role, username, email or password.

Success: **200 User**. Disabling revokes refresh tokens and invalidates access tokens. Supplying enabled increments token version even if unchanged; affected users may need to re-login. Enabling does not restore old tokens. Disabling does not cancel reservations/release occupancy. Errors: 400 validation, 404 USER_NOT_FOUND, 403 ACCESS_DENIED.

### PUT /admin/users/{id}/disable

No body. Compatibility shortcut for patch with `{"enabled":false}`. Success: **200 User**, not 204. Same account/token effects and errors as patch.

### PATCH /admin/restrooms/{id}/status

id is numeric:

```json
{ "status": "CLEANING" }
```

Writable values: AVAILABLE, CLEANING, OUT_OF_SERVICE. OCCUPIED/RESERVED are read states controlled by reservations.

Success: **200 empty body**; refetch dashboard. Maintenance on RESERVED requeues READY while preserving priority and may allocate another room. OCCUPIED maintenance is rejected. Returning to AVAILABLE may immediately allocate a ticket, so final refreshed status can be RESERVED.

Errors: 400 INVALID_RESTROOM_STATUS for manual OCCUPIED/RESERVED; 400 validation for unknown/null enum; 404 RESTROOM_NOT_FOUND; 409 MAINTENANCE_CONFLICT for occupied room; 403 ACCESS_DENIED.

### POST /admin/reservations/{id}/force-complete

id is reservation UUID, not ticket number:

```json
{
  "physicalVacancyConfirmed": true,
  "reason": "Office administrator physically checked that the restroom is vacant."
}
```

Confirmation must be true. reason required/nonblank/max 500. Never automatically set confirmation because a countdown expired: actual physical vacancy must be checked.

Success: **200 full ReservationView**, COMPLETED with completedAt/actualDurationSeconds. Releases room, allocates next ticket and records audit. Only IN_USE is accepted.

Errors: 400 validation for false/missing confirmation or invalid reason; service also defines PHYSICAL_VACANCY_REQUIRED (400); 404 RESERVATION_NOT_FOUND; 409 INVALID_RESERVATION_STATE; 403 ACCESS_DENIED.

There is currently no admin reservation search/list or ticket-to-UUID lookup. Public queues deliberately omit UUIDs. The admin screen needs the UUID through an authorized support workflow; do not assume an ordinary reservation-owner bypass. No audit-list endpoint is available.

## 8. Server-Sent Events

### GET /events

```http
Authorization: Bearer <accessToken>
Accept: text/event-stream
```

No body/query parameters. Success is **200 open SSE stream**, not one JSON document. Native EventSource cannot add Authorization headers; use authenticated fetch streaming or a compatible library. Never put JWTs in query parameters.

Representative frame:

```text
id: 42
event: RESERVATION_READY
data: {"reservationId":"22222222-2222-4222-8222-222222222222","ticketNumber":"RQ-1042"}

```

| Event | Visibility | JSON data |
|---|---|---|
| DASHBOARD_UPDATED on connect | Subscriber | Full Dashboard |
| DASHBOARD_UPDATED later | All authenticated subscribers | `{"resyncRequired":true,"serverTime":"2026-12-01T10:00:00Z"}` |
| RESERVATION_CREATED | Owner | Reservation hint |
| RESERVATION_READY | Owner | Reservation hint |
| RESERVATION_STARTED | Owner | Reservation hint |
| RESERVATION_COMPLETED | Owner | Reservation hint; also after admin override |
| RESERVATION_CANCELED | Owner | Reservation hint |
| RESERVATION_EXPIRED | Owner | Reservation hint |
| RESERVATION_EXTENDED | Owner | Reservation hint |
| RESERVATION_PREFERENCE_CHANGED | Owner | Reservation hint |
| RESERVATION_REALLOCATED | Owner | Reservation hint; maintenance requeue |
| RESERVATION_ENDING_SOON | Owner | Reservation hint |
| RESTROOM_OVERTIME | Owner | Reservation hint |
| RESTROOM_STATUS_CHANGED | All authenticated subscribers | `{"restroomId":1,"status":"CLEANING"}` |
| HEARTBEAT | All authenticated subscribers | `{"serverTime":"2026-12-01T10:00:15Z"}` |

Reservation hint has exactly two fields:

```json
{ "reservationId": "22222222-2222-4222-8222-222222222222", "ticketNumber": "RQ-1042" }
```

It is not a full reservation/dashboard. Changes emit domain events and dashboard resync hints after commit. RESTROOM_STATUS_CHANGED carries the requested administrative status; immediate allocation can change final state, so resync.

Client handling:

1. Login, fetch profile/dashboard, then connect.
2. DASHBOARD_UPDATED with resyncRequired=true means GET /dashboard; otherwise use the full initial Dashboard.
3. Use personal events for notifications and refresh private/current state.
4. Coalesce bursts into one in-flight dashboard request plus a trailing refresh. One transaction can emit several events.
5. HEARTBEAT checks connection/clock; it need not trigger a dashboard fetch each time.
6. Reconnect with bounded exponential backoff and jitter; abort on logout/unmount.
7. Rotate tokens through a shared refresh operation, then recreate the stream with the new header. An open stream does not adopt a new token automatically.
8. Fetch dashboard after every reconnect. IDs are process-local hints, not a durable replay cursor; Last-Event-ID does not replay events.

Streams end around access expiry. Disabled/version-invalidated subscribers are disconnected on next event/heartbeat validation. Logout alone does not immediately revoke access tokens: the client must abort the stream. Delivery is in-memory on one app instance; authoritative reservation state stays in Oracle.

Network chunks are not event boundaries. Use a proper SSE parser: buffer until blank lines, support CRLF/LF, join multiple data lines and ignore comments. Do not call response.json() or read the entire stream as one body.

## 9. Error contract

Representative business error, HTTP 409, application/problem+json:

```json
{
  "type": "about:blank",
  "title": "Conflict",
  "status": 409,
  "detail": "ACTIVE_RESERVATION_ALREADY_EXISTS",
  "instance": "/api/v1/reservations",
  "code": "ACTIVE_RESERVATION_ALREADY_EXISTS"
}
```

instance may be present. Use code for localized messages and HTTP status for control flow. Do not parse the English title. No per-field errors array/map is guaranteed.

Typical bean validation error:

```json
{ "type": "about:blank", "title": "Bad Request", "status": 400, "detail": "Invalid request fields" }
```

Malformed JSON/missing headers/method validation may use detail "Invalid request". Generic validation has no guaranteed business code. Length violations may therefore return generic validation rather than INVALID_PASSWORD; bean validation can precede password mismatch checking.

| Code | HTTP | Frontend response |
|---|---:|---|
| USERNAME_ALREADY_EXISTS | 409 | Ask for another username |
| PASSWORD_MISMATCH | 400 | Highlight confirmation |
| INVALID_PASSWORD | 400 | Check rules/current password |
| INVALID_CREDENTIALS | 401 | Show login failure |
| ACCOUNT_DISABLED | 403 | Clear session/show account unavailable |
| REGISTRATION_DISABLED | 403 | Disable registration/contact admin |
| INVALID_REFRESH_TOKEN | 401 | Clear tokens/re-login |
| REFRESH_TOKEN_EXPIRED | 401 | Clear tokens/re-login |
| ACTIVE_RESERVATION_ALREADY_EXISTS | 409 | Fetch own active reservation |
| RESERVATION_NOT_FOUND | 404 | Resync; retained history may have expired |
| RESTROOM_NOT_FOUND | 404 | Reload rooms/use server IDs |
| INVALID_RESERVATION_STATE | 409 | Resync; do not force stale actions |
| RESERVATION_EXPIRED | 409 | Resync/offer new reservation |
| INVALID_DURATION | 400 | Correct duration |
| RESTROOM_OUT_OF_SERVICE | 409 | Choose eligible preference |
| RESERVATION_ACCESS_DENIED | 403 | Reject another owner's operation |
| EXTENSION_LIMIT_EXCEEDED | 409 | Disable further extension; preserve exit |
| CONCURRENT_MODIFICATION | 409 | Refresh; carefully retry safe/idempotent operations |
| MAINTENANCE_CONFLICT | 409 | Room occupied; require safe operational resolution |
| INVALID_RESTROOM_STATUS | 400 | Use writable statuses only |
| PHYSICAL_VACANCY_REQUIRED | 400 | Require genuine admin confirmation |
| ACCESS_DENIED | 403 | Reject USER admin action |
| USER_NOT_FOUND | 404 | Reload admin user list |

Additional handling:

- Missing/expired/invalid bearer normally returns **401** from Spring Security, often with WWW-Authenticate: Bearer. Body can be empty; do not require ProblemDetail or ACCOUNT_DISABLED. Disabled-account access tokens also fail here.
- Refresh a protected request at most once through the shared refresh operation. Do not loop refresh on login failure or forbidden admin actions.
- Login/register share **10 requests per 60 seconds per direct peer IP**. Limit response is **429**, Retry-After:60, **empty body**. Respect it; use a 60-second fallback if CORS prevents reading the header. Behind a proxy users may share this limit.
- Unhandled errors return **500** with generic detail "Request could not be completed". Show fallback/retry/support UI, not guessed success.
- A timeout/network error does not prove a mutation failed. Reconcile from GET endpoints before repeating a non-idempotent action.
- Framework routing/method/media errors have no stable business-code body contract; handle HTTP status and fallback text.

## 10. React integration workflow

1. Registration returns a user, not tokens; login separately.
2. Store each returned token pair atomically. Keep access tokens in memory where practical. Any persistent refresh storage must account for XSS risk; refresh tokens currently arrive in JSON, not an HttpOnly cookie.
3. Fetch /auth/me for profile/role and /dashboard for all initial state; connect SSE.
4. Public lists use tickets; own activeReservation drives private controls.
5. Disable duplicate clicks while actions are pending. Creation/start/complete/cancel/preference do not have idempotency keys; reconcile after ambiguous failures.
6. READY displays entry deadline; usage countdown begins only after confirmed start.
7. IN_USE always offers explicit exit. At zero show overtime, never automatic release.
8. Logout/password change aborts SSE and clears private cached state.

### Safe JSON/empty-body reader

```ts
export async function readBody<T>(response: Response): Promise<T | null> {
  const text = await response.text();
  if (!text.trim()) return null;
  return JSON.parse(text) as T;
}

// No automatic mutation retries are built into this example.
export async function api<T>(
  path: string, accessToken: string | null, init: RequestInit = {},
): Promise<T | null> {
  const headers = new Headers(init.headers);
  if (accessToken) headers.set('Authorization', `Bearer ${accessToken}`);
  if (init.body != null && !headers.has('Content-Type')) {
    headers.set('Content-Type', 'application/json');
  }
  const response = await fetch(
    `http://192.168.16.106:8081/api/v1${path}`, { ...init, headers },
  );
  const text = await response.text();
  let body: unknown = null;
  if (text.trim()) {
    try { body = JSON.parse(text); }
    catch { body = { message: 'Unexpected non-JSON response' }; }
  }
  if (!response.ok) {
    throw Object.assign(new Error(`API request failed: ${response.status}`), {
      status: response.status, body,
      retryAfter: response.headers.get('Retry-After'),
    });
  }
  return body as T | null;
}

// Reuse this key when retrying the SAME extension action.
const idempotencyKey = crypto.randomUUID();
// await api(`/reservations/${id}/extend`, accessToken, {
//   method: 'POST', headers: { 'Idempotency-Key': idempotencyKey },
// });
```

Do not use these body readers for /events. Fetch SSE with AbortController, inspect status first and parse response.body incrementally.

### Clock and CORS

On dashboard receipt, approximate offsetMs = Date.parse(serverTime) - Date.now(). Draw countdowns using Date.now() + offsetMs. Network delay introduces some error; server decides validity. Refresh offset on dashboard/heartbeat. Clamp countdown at zero; display overtime separately.

Default CORS is same-origin only. A separate React origin requires operator configuration, e.g. APP_CORS_ALLOWED_ORIGINS=http://localhost:5173. Multiple explicit origins are comma-separated; wildcard is rejected. No cookie credentials mode is required.

Allowed methods: GET, POST, PUT, PATCH, OPTIONS. Allowed request headers: Authorization, Content-Type, Idempotency-Key, Last-Event-ID. An HTTPS frontend cannot normally call an HTTP API due to mixed-content restrictions; use an HTTPS API/reverse proxy.

## 11. Current boundaries

- No frontend, email verification, password recovery/reset, email login or self-service profile-edit API.
- No public runtime-settings API; respect returned timestamps/errors.
- No history/search/list API for reservations, admin ticket-to-UUID lookup, audit retrieval or room-creation API.
- Admin user patch cannot change role, username, email or password.
- User responses use uppercase keys/numeric ENABLED; admin timestamp metadata lacks a stable typed date contract.
- Dedicated active-reservation endpoint returns empty 200 when absent; dashboard uses explicit null.
- No If-Match/version request handling; only extension has explicit idempotency.
- Estimates can be null and queue position is not a precise cross-preference start-time guarantee.
- SSE requires resynchronization, not durable replay, and assumes one app instance.
- Account/token changes do not release an occupied room; logout access tokens remain valid until expiry.
- Internal HTTP, process-local rate limiting and explicit CORS are deployment constraints.

This document describes the implemented contract. Update it alongside future controller/DTO changes rather than assuming unimplemented endpoints exist.

## Administrator timeout update — 2026-12-06
ADMIN access tokens issued by login or refresh now expire after 8 hours and return expiresIn=28800. USER access tokens continue to return expiresIn=900 by default. Schedule refresh using the response's expiresIn or JWT exp, not a hardcoded 15-minute timer. Existing tokens are not extended retroactively. Refresh tokens retain the existing 7-day behavior; this change is not an inactivity timeout or an absolute session limit. Account disable/password change checks still apply immediately to requests.

## Optional mobile number and turn SMS — 2026-12-06
POST /auth/register now accepts optional mobileNumber. Omit it, use null or an empty string for no SMS. When supplied it must be an 11-digit Iranian mobile number matching 09[0-9]{9}, e.g. 09123456789 (illustrative only). Invalid numbers return 400 validation. Registration remains compatible with requests without this field. User responses now include nullable MOBILE_NUMBER; admin user-list responses also include it. Mobile numbers are not added to public room/queue/SSE DTOs.

Example registration addition: "mobileNumber": "09123456789". The frontend registration form must forward this optional field; the existing frontend repository is not modified automatically by this backend change.

Authenticated PUT /api/v1/auth/me/mobile-number replaces the current user's mobile number. ADMIN PUT /api/v1/admin/users/{id}/mobile-number replaces a specified user's mobile. Request body: {"mobileNumber":"09123456789"}; null or empty string clears it. Both return 200 User, with MOBILE_NUMBER. Invalid input is 400; unauthorized admin use is 403 ACCESS_DENIED; unknown user is 404 USER_NOT_FOUND. These changes do not revoke sessions. Admin-created accounts can use this endpoint to set their number after creation.

A transition to READY queues an SMS for the owner when a number exists. A reallocation/new READY version has its own message ID. SMS delivery is asynchronous and does not replace SSE/dashboard, extend the entry deadline or confirm entry. A missing number never blocks reservation creation. Adding a number after a READY event does not resend a previously skipped message; it applies to future turns.

Gateway payload: messageId (unique ready-event ID), messageText (Persian turn reminder including ticket label), mobileNumber, priorityNumber=5, ttl=3 and messageType=NOTIFICATION. TTL is passed through as supplied; its unit/delivery behavior belongs to the gateway contract. HTTP 2xx with sendingStatus=SUCCESS is recorded as ACCEPTED, not proof of messenger delivery. A sendingStatus of FAILED or an HTTP error is recorded as FAILED; empty responses, NONE and unrecognized statuses are UNKNOWN; ambiguous network/interruption results are UNKNOWN and are not automatically resent because provider idempotency has not been confirmed. Queue state is rechecked before sending to suppress stale/expired/started turns; an SMS already in transit can still arrive after state changes. The UI always uses live server state as authority.
