# Frontend Business Guide — Restroom Queue

Audience: frontend engineers, designers and product owners. Reviewed: 2026-12-01.

This document explains why each API exists, when to use it and what its result means for the user experience. For exact request/response fields, status codes and examples, use [Frontend API Integration Guide](FRONTEND_API_GUIDE.md). This guide describes the implemented product; proposed or missing features are explicitly identified.

## 1. Product purpose

The office has two single-person restrooms: Iranian-style and Western-style. Employees can request a particular type or accept either type, receive a fair turn, confirm actual entry and explicitly confirm exit.

The backend manages reservations and reported occupancy. It has no physical occupancy sensor. A time estimate is useful for planning but does not prove that a person has left. The central business rule is therefore:

**Never represent an occupied restroom as available merely because its estimated usage time has elapsed.**

The frontend should answer four questions clearly:

1. What is the current state of each restroom?
2. What are my options and approximate waiting times?
3. What is happening to my own ticket?
4. What action, if any, do I need to take now?

## 2. People and permissions

| Actor | Business responsibilities |
|---|---|
| USER | View availability and public ticket queues; create and manage their own reservation; confirm entry/exit |
| ADMIN | Manage accounts and maintenance; resolve a reported abandoned occupancy after physically verifying vacancy |

An administrator can also participate as a normal user. Administrator status does not grant ownership of another person's reservation through ordinary reservation endpoints. Use the explicit administrator override for the exceptional vacancy-resolution workflow.

Public queues show ticket labels rather than names. The UI must preserve this privacy boundary: show another person's ticket position, not their identity or personal usage history.

## 3. Business vocabulary

| Term | Meaning for the frontend |
|---|---|
| Restroom | One physical single-person facility |
| Preference | The types the requester accepts: IRANIAN, WESTERN or ANY |
| ANY | One ticket eligible for either room, not two bookings and not a third facility |
| Reservation | The durable record of one request and its lifecycle |
| Ticket number | A friendly public label, such as RQ-1042 |
| Reservation ID | The technical identifier used in reservation actions; it differs from the ticket label |
| Active reservation | A WAITING, READY or IN_USE request; each account can have only one across the whole system |
| READY deadline | The time by which the user must confirm entry |
| Estimated end | A planning estimate calculated from confirmed entry time |
| Overtime | Reported occupancy continuing beyond that estimate; it is still occupancy |
| Uncertain estimate | The backend cannot give a reliable waiting-time number; it does not mean zero wait |

## 4. Two related state machines

### Reservation: the employee's journey

| State | Business meaning | Recommended presentation | User actions |
|---|---|---|---|
| No active ticket | Employee is not currently participating | Preference/duration form | Join/request |
| WAITING | Request is queued for an eligible room | Ticket, global queue position, estimate or uncertainty | Cancel; change preference |
| READY | A room is held for this person, but entry has not been confirmed | Prominent turn alert, assigned room, entry countdown | Confirm entry; cancel |
| IN_USE | User reported entering the assigned room | Usage countdown or overtime indicator | Confirm exit; extend estimate |
| COMPLETED | User confirmed exit, or an admin resolved verified vacancy | Completion confirmation | Create another request when needed |
| CANCELED | User withdrew before entry | Cancellation confirmation | Create another request when needed |
| EXPIRED | Entry was not confirmed before the READY deadline | Explain missed turn | Create a new request to rejoin |

Normal transitions:

```text
WAITING -> READY -> IN_USE -> COMPLETED
WAITING -> CANCELED
READY   -> CANCELED
READY   -> EXPIRED
```

Maintenance can exceptionally move READY back to WAITING while preserving original priority. If another eligible room is free, that ticket can immediately become READY there. Explain reassignment rather than presenting it as user cancellation or punishment.

Terminal tickets never become active again. Rejoining creates a new reservation and ticket.

### Restroom: the physical facility's reported state

| State | Business meaning | UI interpretation |
|---|---|---|
| AVAILABLE | Open for allocation | May be assigned immediately if no earlier eligible ticket takes priority |
| RESERVED | Held for a READY user | Not free; user has not yet confirmed entry |
| OCCUPIED | Assigned user confirmed entry | Not free, even if remaining time is zero |
| CLEANING | Temporarily unavailable for cleaning | Show maintenance state; do not offer a new specific request for this room |
| OUT_OF_SERVICE | Unavailable due to a facility issue | Show unavailable state; do not offer a new specific request for this room |

A room being AVAILABLE does not promise that the current viewer gets it: allocation checks earlier eligible tickets transactionally. Always use the reservation creation result to decide whether to show WAITING or READY.

## 5. Queue fairness and estimates

Requests are ordered by a database-generated FIFO sequence. A specific-preference ticket can only use that type; an ANY ticket can use either type, once.

When a room is free, the oldest eligible ticket receives it. An older ticket waiting specifically for the other room does not prevent allocation of a room it cannot use. When both rooms are free, the allocator uses a deterministic tie-break for ANY to preserve a room needed by the next specific-preference ticket where possible.

Changing a WAITING preference is treated as changing the request and moves it to the back. Even selecting the same preference again has this effect. The UI should explain the consequence before submitting, and should not submit automatically when simply opening a selector.

Queue position is global among WAITING tickets, not a guarantee of how many physical visits will occur before this user enters. Different room preferences can progress at different rates. An ANY ticket may appear in both room panels for compatibility display, but the global waiting count must count it once.

Estimates include current usage and expected entry delay. They can change because someone exits early, extends, misses entry, changes preference, cancels or because maintenance affects availability. Treat them as estimates, not appointments or service-level guarantees.

An unknown estimate should be shown as “Waiting time uncertain” or “Unavailable estimate”, not zero. Overtime never turns an occupied room green. Use the server's timestamps and serverTime for countdowns, and resynchronize after changes.

## 6. API-to-business mapping: accounts and sessions

| API | Business purpose | UI trigger / screen | Meaning of success and next step |
|---|---|---|---|
| POST /api/v1/auth/register | Let an employee create their own ordinary account | Registration form | Account created and enabled as USER; proceed to login because registration does not return tokens |
| POST /api/v1/auth/login | Establish the employee's session | Login form | Save token pair, load profile and dashboard, start authenticated updates |
| POST /api/v1/auth/refresh | Keep an active session usable without repeatedly asking for a password | Session infrastructure, not a product button | Replace both tokens; use one coordinated refresh operation across pending requests |
| POST /api/v1/auth/logout | End the client's use of the session and revoke the account's refresh sessions | Sign-out action | Clear local session and disconnect updates; it does not cancel a ticket or confirm exit |
| GET /api/v1/auth/me | Identify the current person and their role | App initialization and profile/navigation | Render name and USER/ADMIN navigation; do not infer role from a JWT role claim because none is supplied |
| PUT /api/v1/auth/change-password | Let an authenticated employee change their password | Account security form | Existing tokens are invalidated; clear session and request login with the new password |

Public registration never lets a requester choose administrative privileges. Disabled accounts cannot participate through authenticated APIs. Disabling an account is an account-control operation, not evidence that the physical restroom is vacant.

Logout currently revokes all refresh tokens for the account. Previously issued access tokens can remain valid until expiry; the client must still stop using them immediately. Consider an explicit “You are still marked as using the restroom” reminder before sign-out if the user is IN_USE. Do not silently call complete on logout, page close or browser unload.

## 7. API-to-business mapping: viewing the office

| API | Business purpose | UI trigger / screen | Meaning of success and next step |
|---|---|---|---|
| GET /api/v1/dashboard | Provide a coherent overview of rooms, public queue and the viewer's own participation | Dashboard opening, reconnect, event-triggered resync | Render the main screen from one snapshot; includes serverTime and own active reservation |
| GET /api/v1/restrooms | Show the two facilities and their availability/timing | Room overview or selection screen | Render room cards with status and compatible queue; use dashboard instead when own state is also needed |
| GET /api/v1/restrooms/{id} | Focus on one physical facility | Room detail panel | Show that room's current state and compatible waiting tickets |
| GET /api/v1/restrooms/{id}/queue | Explain demand for a particular facility | Expanded queue panel | Show public ticket entries; ANY entries can also appear in the other room's list |

Prefer dashboard for initial main-screen loading. Combining several separate calls can briefly produce snapshots taken at different moments. Do not block all rendering just because an estimate is unknown; availability and own state still matter.

Room remainingSeconds can be zero while RESERVED or OCCUPIED. The authoritative availability field is restroomStatus, not the timer.

## 8. API-to-business mapping: employee reservations

| API | Business purpose | UI trigger | Meaning of success and next step |
|---|---|---|---|
| POST /api/v1/reservations | Request a turn with preference and estimated usage duration | “Join queue” / “Request restroom” | Result may be WAITING or immediately READY; render the returned state rather than assuming a queue was joined |
| GET /api/v1/reservations/me/active | Recover the viewer's current participation | Page reload, ambiguous creation result, session restoration | Restore active ticket controls; an empty response means no active ticket |
| GET /api/v1/reservations/{id} | Retrieve one own ticket, including retained terminal status | Ticket detail or reconciliation after an uncertain action | Render current state; does not provide another user's reservation even to an admin on this route |
| POST /api/v1/reservations/{id}/start | Confirm actual entry into the assigned facility | Explicit “I have entered” confirmation while READY | Changes to IN_USE; usage estimate begins now |
| POST /api/v1/reservations/{id}/complete | Confirm actual exit and allow the next eligible person to enter | Explicit “I have exited” action while IN_USE | Changes to COMPLETED; room is released and another ticket may become READY immediately |
| POST /api/v1/reservations/{id}/cancel | Withdraw before using the facility | Cancel while WAITING or READY | Changes to CANCELED; a held room is released and queue updates |
| POST /api/v1/reservations/{id}/extend | Update the expected usage duration while still inside | “Extend estimate” while IN_USE | Adds the configured increment; affects waiting estimates and notifies others through resync |
| PATCH /api/v1/reservations/{id}/preference | Change which facility types the waiting employee accepts | Confirmed preference edit while WAITING | Moves ticket to queue tail; may immediately allocate an eligible free room |

### Entry versus receiving a turn

READY means the office has held a room for the employee. It does not mean the employee is already inside. Present two distinct concepts: “Your turn — please enter by …” and “You are using the restroom.” Only the start action crosses that boundary.

If the deadline passes, the scheduler releases the held room and marks the ticket EXPIRED. The UI can disable entry at the deadline, but must refresh to learn the authoritative state. An entry request near the deadline may fail because expiration already won the race; explain the missed turn and offer a new request.

### Exit versus cancellation

Cancellation is withdrawal before entry. It is not available during IN_USE. Confirmed exit is the business action that frees reported physical occupancy. Never substitute cancel for complete or automatically complete when navigating away.

Duplicate completion is rejected. If a timeout makes its outcome unclear, reload the reservation/dashboard; a COMPLETED result already represents success, and another ticket may now hold that room.

### Duration extension

Extension changes an estimate; it does not purchase extra priority or evict the current occupant at a limit. The current increment is five minutes and total limit is sixty minutes, but these are configurable. The API does not accept a custom extension amount.

Use one Idempotency-Key per intentional extension and reuse it only for retries. Reusing the key prevents accidental double extension after a network failure. A new click represents a new action and needs a new key. The saved response for an old key may be older than the current state; resync rather than replacing a newer dashboard with it.

An overtime extension adds to the prior estimated end, not necessarily to the current time. It can leave the estimate in the past. Continue displaying overtime if that is the server's current state.

## 9. API-to-business mapping: administration

| API | Business purpose | UI trigger / screen | Meaning of success and next step |
|---|---|---|---|
| GET /api/v1/admin/users | Review office accounts | Administrator user-management screen | Show enabled/disabled users; no passwords or hashes |
| POST /api/v1/admin/users | Provision an account on behalf of an employee or another administrator | Admin create-user form | Account is created with explicitly chosen role/enabled state; no login session is issued for that new user |
| PATCH /api/v1/admin/users/{id} | Edit supported account fields or enable/disable access | Admin edit-user action | Applies firstName, lastName and/or enabled; cannot change role, username, email or password in this release |
| PUT /api/v1/admin/users/{id}/disable | Shortcut for revoking account access | Admin disable-account action | Equivalent business outcome to patching enabled=false; returns the updated user |
| PATCH /api/v1/admin/restrooms/{id}/status | Take a facility into cleaning/out-of-service or return it to allocation | Facility-management controls | Refetch dashboard: returning to AVAILABLE can immediately allocate a waiting ticket, yielding RESERVED |
| POST /api/v1/admin/reservations/{id}/force-complete | Resolve reported occupancy when a person did not confirm exit, after vacancy verification | Exceptional admin resolution dialog | Completes IN_USE reservation, records reason/audit, releases room and runs allocation |

### Account administration

Admin-created users differ from public registration: administrators choose USER/ADMIN and must send enabled explicitly. Omitting enabled in the current request defaults to false. Make this control explicit rather than relying on omission.

Disabling an account revokes refresh tokens and invalidates access tokens. It does not remove a waiting ticket or release an occupied room. If an account is disabled during occupancy, an administrator must resolve physical occupancy through the proper vacancy workflow rather than assuming it ended.

An administrator can invalidate their own session by editing their own enabled state. Successful account edits should not imply that old tokens remain valid; supplying enabled increments the account's token version even if its value is unchanged.

### Maintenance

Administrators may request AVAILABLE, CLEANING or OUT_OF_SERVICE. RESERVED/OCCUPIED are derived states and cannot be manually assigned.

Maintenance on an OCCUPIED room is rejected. If the room is RESERVED for a READY user, maintenance requeues that ticket with its original priority and attempts reassignment. Existing waiting tickets are preserved. New specific requests for an unavailable room are rejected; new ANY requests are rejected when neither room accepts reservations.

Explain a maintenance conflict and require an appropriate human resolution. Do not chain an automatic force-complete simply to make the maintenance request succeed.

### Verified vacancy override

This is a physical-safety confirmation, not a timer-cleanup shortcut. Require both a genuine physical-vacancy confirmation and an explanatory reason. The backend audits the override. Only IN_USE can be force-completed; it is not an administrator cancellation API for WAITING/READY.

The current public queues intentionally expose only ticket labels, not reservation UUIDs. There is no admin reservation listing/search or ticket-to-UUID lookup API. An admin resolution screen needs an authorized way to obtain the reservation UUID, such as a user-supplied support reference. Do not invent a lookup or treat a ticket number as the UUID. There is no audit-retrieval API yet either.

## 10. API-to-business mapping: real-time updates

**GET /api/v1/events** keeps the dashboard and personal notifications current without continuous polling. It requires authenticated fetch-based SSE; native EventSource cannot attach the required bearer header.

The first DASHBOARD_UPDATED contains a complete current dashboard. Later DASHBOARD_UPDATED events generally contain a resyncRequired hint: fetch the dashboard, rather than treating that hint as the complete new screen state.

| Event | Business interpretation / suggested UI reaction |
|---|---|
| RESERVATION_CREATED | A request exists; reconcile the ticket card |
| RESERVATION_READY | It is the user's turn; prominently alert and show entry deadline/room |
| RESERVATION_STARTED | Entry confirmed; switch to usage controls |
| RESERVATION_COMPLETED | Reported occupancy ended; show completion and refresh rooms |
| RESERVATION_CANCELED | Request withdrawn; remove active controls |
| RESERVATION_EXPIRED | Entry deadline missed; explain and offer a new request |
| RESERVATION_EXTENDED | Expected usage changed; refresh timing |
| RESERVATION_PREFERENCE_CHANGED | Request changed and moved to queue tail; refresh position |
| RESERVATION_REALLOCATED | Maintenance affected a held turn; explain requeue/reassignment |
| RESERVATION_ENDING_SOON | Personal reminder that estimated usage is nearly over; do not force exit |
| RESTROOM_OVERTIME | Current user is beyond estimate; keep exit/extension controls visible |
| RESTROOM_STATUS_CHANGED | Administrator changed facility availability; refresh final state |
| DASHBOARD_UPDATED | Initial snapshot or signal to fetch latest overview |
| HEARTBEAT | Connection/clock information, not a product notification |

Reservation events are personal and contain a reservation ID/ticket hint, not the full updated record. Facility/dashboard hints are shared with authenticated subscribers. Do not show personal event details as office-wide notifications.

Several events may result from one action. For example, an exit may complete one ticket and make the next READY. Coalesce dashboard refreshes and avoid showing duplicate notifications for the REST response plus the same SSE event.

On reconnect, always fetch a fresh dashboard. Event IDs are not a durable history/replay guarantee. If updates disconnect, show a reconnecting/stale indicator rather than silently presenting old availability as certain. Recreate the stream after access-token refresh; abort it on logout.

## 11. End-to-end user scenarios

### A. Immediate use

1. Load dashboard; user has no active ticket.
2. User chooses a preference and estimated duration, then creates a reservation.
3. Response is READY; show assigned room and entry deadline.
4. User physically enters and confirms through start.
5. Show IN_USE countdown based on estimatedEndAt.
6. User physically exits and confirms through complete.
7. Refresh dashboard; another employee may already have the next READY ticket.

### B. Waiting for a specific type

1. Specific room is occupied; create still accepts a waiting request.
2. Response is WAITING; show public ticket and global queue position.
3. SSE/resync updates estimates as office state changes.
4. On READY, alert user and show the actual assigned room/deadline.
5. Continue explicit entry/exit workflow.

### C. Accepting either room

1. User chooses ANY, creating exactly one reservation.
2. The ticket can be compatible with both queue panels.
3. Backend assigns one actual room; use returned restroomId to direct the user.
4. Do not ask the user to start a second reservation for the other room.

### D. Missed turn

1. Ticket becomes READY but user does not confirm entry.
2. Local deadline display reaches zero; disable entry and refresh.
3. Backend expires the ticket and can allocate the room to the next employee.
4. Explain EXPIRED; rejoining creates a new ticket, not restoration of the old one.

### E. Overtime

1. Usage estimate reaches zero while reservation stays IN_USE.
2. Room remains OCCUPIED; estimates may become uncertain.
3. Current user can extend within limits or explicitly confirm exit.
4. Waiting users see uncertainty, not a falsely available facility.

### F. Cleaning affects a held turn

1. Administrator sets a RESERVED room to CLEANING.
2. Its READY ticket is requeued at its preserved priority.
3. It may immediately be assigned to another compatible room.
4. Notify the affected user and render the refreshed assignment; do not present old room/deadline as current.

## 12. Business meaning of common errors

| Error/situation | What it means | Recommended user-facing behavior |
|---|---|---|
| ACTIVE_RESERVATION_ALREADY_EXISTS | User already participates somewhere in the office | Restore current ticket instead of offering a second booking |
| INVALID_RESERVATION_STATE | UI action no longer fits authoritative state | Refresh; explain that the ticket changed |
| RESERVATION_EXPIRED | Entry was too late | Explain missed turn and rejoin option |
| RESTROOM_OUT_OF_SERVICE | Preference has no facility accepting new requests | Offer an eligible alternative, not a fabricated wait time |
| EXTENSION_LIMIT_EXCEEDED | Further estimated extension is disallowed | Keep occupancy/exit intact; do not auto-release |
| MAINTENANCE_CONFLICT | Person is reported inside | Require safe human handling; do not auto-override |
| RESERVATION_ACCESS_DENIED / ACCESS_DENIED | Action exceeds user's rights | Reject action; do not expose another person's private data |
| CONCURRENT_MODIFICATION | Concurrent work prevented this attempt | Resync and retry only when safe |
| Invalid/expired refresh token | Session can no longer be continued | Clear session and show login |
| Disabled account | Access is revoked | Explain account unavailability; do not assume its physical occupancy ended |
| Rate limit | Too many login/registration attempts from the same peer | Respect Retry-After; do not create an immediate retry loop |
| Timeout after mutation | Client does not know whether server committed | Reconcile own reservation/dashboard before repeating action |

Technical error shapes and HTTP mappings are in the API guide. Do not display raw exception details or treat every 401 as a reason to retry indefinitely.

## 13. Supporting operational endpoint

**GET /actuator/health** is outside /api/v1. It reports service/database health for deployment and optional connection indicators. UP means the backend is healthy; it says nothing about restroom availability. It does not replace /dashboard and should not be used to calculate queue state.

Swagger/OpenAPI are developer references, not business workflows for end users.

## 14. Frontend boundaries and acceptance checklist

The backend does not currently offer password recovery, email verification, reservation history browsing, administrator reservation search, ticket-to-UUID lookup, audit browsing or dynamic room creation. Do not build screens that assume these endpoints already exist.

Before handing off the frontend, verify:

- Registration leads to login rather than assuming it created a session.
- USER and ADMIN navigation follows /auth/me, while backend remains the authorization authority.
- A user has at most one active ticket across both room cards.
- Create handles both WAITING and immediate READY.
- READY and IN_USE are visually distinct; usage timing starts only after entry.
- Entry/exit actions require explicit user intent, not timers/page lifecycle hooks.
- Overtime remains occupied and unknown estimates are never shown as zero.
- Preference editing explains loss of queue priority.
- ANY is not counted twice globally.
- Extension retries reuse a key; new actions use a new key.
- Maintenance reassignment refreshes room/deadline rather than preserving stale values.
- Public queues do not expose employee identities or private histories.
- SSE reconnect/resync and expired-session recovery work without duplicate actions.
- Admin overrides require real vacancy confirmation and reason.
- Disabling/logging out does not silently free an occupied room.

Keep this business guide and the technical API guide synchronized whenever backend behavior changes.

## Turn SMS addition — 2026-12-06
Employees can optionally provide mobileNumber during registration or update it through the authenticated mobile-number API. No number means normal queue/SSE behavior without SMS; registration and reservations remain available. On READY, the system queues a Persian reminder containing the ticket label and asks the employee to confirm entry before the deadline. SMS is supplemental: it neither extends the grace period nor proves entry. An accepted gateway request is not a delivery receipt. A delayed message must not enable an action that the current reservation state no longer permits. Phone numbers remain private to the account/admin APIs. No real sample number is assigned to an account automatically.
