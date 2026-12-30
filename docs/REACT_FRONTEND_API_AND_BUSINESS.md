# LooQ React integration and business rules

[Frontend changes for API 1.2.0 (Persian)](FRONTEND_SYNC_FA.md) · [OpenAPI JSON](looq-openapi.json)

Use GET /restrooms/nearest?grouped=true for available and alternatives. The default response remains an ordered array.

Backend release `5821d67` · React 19 · TypeScript · TanStack Query 5 · Axios

Use this guide to implement the screens and state transitions. [Release API reference](RELEASE_API.md) covers the route inventory. The running service publishes OpenAPI at `/v3/api-docs`. All paths below are relative to `/api/v1`. Include that prefix once in `VITE_API_BASE_URL`.

## 1. Start a session and route the user

1. Register with `POST /auth/register`. Send firstName, lastName, username, password and confirmPassword. Optional fields are email, mobileNumber, organizationId, organizationCode and teamId. Passwords must match. A team requires an organization. When both organization identifiers are sent they must agree.
2. Registration returns a profile with HTTP 201. Sign in separately using `POST /auth/login` with username and password. Keep the existing shared refresh flow for `POST /auth/refresh`. A refresh token is consumed once, even when both streams and HTTP requests need renewal together.
3. Fetch `GET /auth/me` after login. Keep onboarding and platform administration reachable without a primary team. Use the profile to decide which actions to offer. The server authorizes each request.
4. On logout, abort both streams, clear user-specific queries and local reservation history, and call `POST /auth/logout` with the current credentials. Password changes use `PUT /auth/change-password` with currentPassword, password and confirmPassword. Sign in again after success.

The organization directory requires authentication. For a first visit without a known organization code or ID, let the user register without a selection and choose after login. Never request the protected directory from the anonymous registration form.

### Wire format

Extend `frontend/src/features/auth/types/auth.types.ts` and `features/auth/utils/toUser.ts`. Preserve the uppercase legacy fields, including `ID`, `FIRST_NAME`, `LAST_NAME`, `USERNAME`, `EMAIL`, `ROLE`, `ENABLED` and `MOBILE_NUMBER`. The additional properties use camelCase. Keep these properties through validation, normalization, cached profiles and mocks.

```ts
type ProfileScope = {
  organizationId: number | null
  organizationName: string | null
  teamId: number | null
  teamName: string | null
  unitNumber: number | null
  floorId: number | null
  floorName: string | null
  floorNumber: number | null
  membershipStatus: 'PENDING' | 'ACTIVE' | 'REJECTED' | null
  membershipReason: string | null
  onboardingStatus: 'ORGANIZATION_REQUIRED' | 'PENDING_APPROVAL' | 'COMPLETED'
  platformRole: 'USER' | 'SUPER_ADMIN'
  floorAdminFloorIds: number[]
  managedTeamIds: number[]
  avatarSvg: string | null
}
```

| Profile state | Render and next action |
|---|---|
| No membership | Show organization selection or a creation ticket. Defer queue requests. |
| PENDING | Show the request and a refresh button. Refetch the profile on focus. |
| REJECTED | Show membershipReason when present and allow a new request. |
| ACTIVE, no team | Allow shared rooms and team creation. Select a floor or use the dashboard default. |
| ACTIVE, primary team | Open the home dashboard and offer a floor switcher. |
| SUPER_ADMIN | Offer platform administration independently of membership. Booking still requires active membership in the room's organization. |

### Organization and team selection

* Load `GET /organizations`, then `GET /organizations/{orgId}/floors` and `GET /organizations/{orgId}/teams?floorId=2`. Clear dependent selections when the organization or floor changes. An empty team list is valid.
* Submit `POST /organizations/{orgId}/members` with `{"teamId":15}` or `{"teamId":null}`. The response is empty. Refetch the profile. Only a super administrator can approve a teamless request.
* If the organization is missing, submit `POST /tickets` with `{"name":"North Office","code":"NORTH_01"}`. Codes accept 1–40 ASCII letters, digits, underscores or hyphens. Approval creates the organization. A requester with an active membership keeps it.
* Any active member may send `POST /organizations/{orgId}/teams` with `{"floorId":2,"name":"Support","unitNumber":204}`. Refresh the team directory and profile immediately. The creator manages the new team and retains their primary team. Management alone does not grant use of that team's dedicated rooms.

## 2. Choose a room and reserve

Keep the user's primary floor, the viewed floor and the active reservation's floor separate. A user can have **one active reservation across all floors**. Changing the viewed floor must never dismiss the active reservation card.

| User action | API and UI behavior |
|---|---|
| Open dashboard | `GET /dashboard` or `GET /dashboard?floorId=2`. Use the returned floorId, floorName, floorNumber and serverTime. A teamless member defaults to the lowest floor number. Show setup guidance if the organization has no floors. |
| Find nearest | `GET /restrooms/nearest?floorId=2&locationNumber=204&restroomPreference=ANY`. All three parameters are optional. Preserve server order by availability, same floor, floor distance and location distance. Show busy alternatives and their estimatedWaitingSeconds. Null means unknown. |
| Scan a QR code | Resolve `GET /organizations/{orgId}/restrooms/{restroomId}` before navigation. Use the returned floorId. Confirm the room and location before booking. On denial or missing room, stop and offer a new scan. |
| Reserve any eligible room | `POST /reservations` with floorId, restroomPreference and estimatedDurationMinutes. Omit restroomId. |
| Reserve the scanned room | Send the exact payload below. A busy operational room creates a WAITING ticket for that room. Keep requestedRestroomId even when restroomId is null. |

```json
{
  "floorId": 2,
  "restroomId": 17,
  "restroomPreference": "ANY",
  "estimatedDurationMinutes": 5
}
```

Use numeric IDs for organizations, floors, teams and rooms. Reservation and user IDs are strings. Room types are IRANIAN and WESTERN. ANY is a preference. Shared rooms have a null teamId. Show locationNumber, locationDescription and accessible. Key cards by restroomId because a floor can have several rooms of the same type.

AVAILABLE can be assigned immediately. RESERVED and OCCUPIED can accept a queue. Exclude disabled, CLEANING and OUT_OF_SERVICE rooms from booking. An empty recommendation array means no eligible operational room matched.

### Reservation lifecycle

| Status | Allowed controls and business rules |
|---|---|
| WAITING | Cancel or change preference. Changing preference moves the ticket to the tail and retains an exact-room restriction. Explain that before saving. |
| READY | Show the assigned room, floor and countdown to expiresAt. Start only after physical entry. Cancel if the user will not enter. |
| IN_USE | Offer extend and complete. Reaching estimatedEndAt signals overtime. The room remains occupied until checkout. |
| COMPLETED | Show the summary and optional feedback. |
| CANCELED or EXPIRED | Close the active card, retain the summary and allow a new reservation. |

Allocation follows FIFO among eligible tickets. A later ticket may use a room that an earlier ticket cannot use. Never promote tickets in the client. The release defaults are 1–30 initial minutes, 120 seconds to enter, five minutes per extension and 60 minutes total. Derive timers from server timestamps with the existing serverClock. At zero, refetch and let the server resolve the state.

* Read `GET /reservations/me/active` and `GET /reservations/{id}`. An empty 200 active response means null. Preserve organizationId, floorId, teamId and requestedRestroomId along with existing ticket and time fields.
* Use empty-body POST requests to `/reservations/{id}/start`, `/complete`, `/cancel` or `/extend` under the same reservation path. For extension generate one `Idempotency-Key` per intentional click and reuse it only for retries of that action. The extension response contains estimatedDurationMinutes and estimatedEndAt.
* Send `PATCH /reservations/{id}/preference` with `{"restroomPreference":"WESTERN"}`. Hide incompatible choices for exact reservations. If creation times out, reconcile with the active endpoint before attempting another POST.
* Submit `POST /reservations/{id}/feedback` once after completion. The owner may supply any combination of rating (integer 1–5), issueCategories (up to 20 nonblank strings of at most 60 characters each) and comment (up to 500 characters). Require at least one value. A conflict can mean feedback already exists or the reservation is ineligible.

## 3. React Query and live updates

The existing `queueKeys.dashboard` is a single cache key. Update its readers and writers together in `queueQueries.ts`, `dashboardCache.ts`, `useDashboard.ts`, `reservationMutations.ts` and `createLiveEventHandler.ts`. Scope the dashboard by viewer and floor. Keep the current reservation independent of the selected floor.

```ts
const dashboardKey = (userId: string, orgId: number, floorId?: number) =>
  ['queue', 'dashboard', userId, orgId, floorId ?? 'home'] as const

const activeKey = (userId: string) => ['queue', 'active', userId] as const

type Page<T> = { items: T[], page: number, size: number, total: number }
```

Add endpoint builders in `frontend/src/config/endpoints.ts`. Pass the TanStack Query abort signal through the existing HTTP client. Keep the existing 30-second fallback polling. Invalidate all dashboard keys for the current viewer and organization after a mutation affecting multiple floors. Clear scoped data when the signed-in user or organization changes.

1. Keep one authenticated `GET /events` connection for the home dashboard and personal reservation notifications. Open a second `GET /events?floorId=2` when viewing a different floor. Reuse `shared/realtime/connectEventStream.ts` with bearer headers. Never include a token in the URL.
2. Give each stream its own AbortController. In a React effect, abort the floor stream on floor change or cleanup. Guard late callbacks against the old viewer and floor. Keep the main stream mounted at session level.
3. The first DASHBOARD_UPDATED contains the full dashboard. Write it to the key captured by that connection. A later payload with resyncRequired=true invalidates that key. Do not store a resync flag as a dashboard. Ignore HEARTBEAT for data refresh while syncing serverTime when available.
4. On personal events such as RESERVATION_READY, refresh the active reservation and its floor. Show the ticket alert once on the main connection even while another floor is visible. After reconnect, refetch authoritative state. SMS delivery is optional and cannot drive the UI.

## 4. Administration

Use platformRole and both assignment arrays independently. Legacy ROLE=ADMIN alone does not confer super administrator privileges. A user may manage several teams and floors simultaneously.

| Scope | Screen actions |
|---|---|
| SUPER_ADMIN | Create organizations and floors, resolve tickets, assign floor admins, manage users, review all organizations and resolve teamless membership requests. |
| FLOOR_ADMIN | Manage assigned floors' rooms, resolve memberships for teams on those floors, view feedback and perform manual checkout there. |
| TEAM_MANAGER | Resolve requests for managed teams and perform manual checkout of their members, including when a member uses a different floor. |
| USER | Perform ordinary member actions and create teams when active. |

Administrative lists use zero-based page and size 1–100, default 20. Display total from the response. For counters request size=1. Include the viewer, organization, filters and page in query keys. Reset page to zero when filters change.

| Screen | Requests |
|---|---|
| Organizations | POST /organizations with name and code. POST /organizations/{orgId}/floors with name and floorNumber. |
| Tickets | GET /admin/tickets with optional status. Show requesterName. POST /admin/tickets/{id}/approve or the sibling reject route with an optional reason object. |
| Members | GET /organizations/{orgId}/members with optional floorId, teamId and status. Render null team and floor safely. POST /organizations/{orgId}/members/{userId}/approve or the sibling reject route. |
| Floor admins | GET and PUT /organizations/{orgId}/floors/{floorId}/admins return arrays of userId, firstName, lastName and username. PUT replaces the full selection using `{"userIds":["u1","u2"]}`. Confirm clearing all before sending an empty userIds array. |
| Rooms | GET or POST /organizations/{orgId}/restrooms. PUT /organizations/{orgId}/restrooms/{restroomId} replaces details. Include floorId, teamId, name, locationNumber, locationDescription, restroomType, accessible and enabled. PATCH the room's /status with `{"status":"CLEANING"}`, OUT_OF_SERVICE or AVAILABLE. RESERVED and OCCUPIED are server-controlled. |
| Active use | GET /admin/reservations?status=IN_USE with optional floorId and teamId. Preserve ascending startedAt order. Show userFirstName, userLastName, teamName and restroomName. |
| Feedback | GET /admin/feedback with optional floorId. GET /admin/feedback/{reservationId} for detail. Keep reports free of member identity. |
| Users | GET /admin/users returns the legacy array without paging parameters. Supplying page or size returns a page. POST /admin/users accepts firstName, lastName, username, password, optional email, role and enabled. Warn that ADMIN grants SUPER_ADMIN. PATCH /admin/users/{id} changes firstName, lastName or enabled. |

For manual checkout, show the selected ticket, room and floor. Require an unchecked-by-default physical vacancy checkbox and a nonblank reason of at most 500 characters. POST to `/admin/reservations/{id}/manual-checkout` with `{"physicalVacancyConfirmed":true,"reason":"Checked the empty room in person"}`. The existing force-complete route also works. Disable repeat submission. The server audits the actor, time and reason and promotes the next eligible ticket atomically. On a conflict, refresh the list and dashboard. Never substitute the next reservation ID.

## 5. Profile privacy and validation

* PUT /auth/me/mobile-number and PUT /admin/users/{id}/mobile-number accept `{"mobileNumber":"09123456789"}` or `{"mobileNumber":null}`. Use a text input with inputMode="tel" to preserve the leading zero. Validate with `/^09[0-9]{9}$/`. Send explicit null when clearing. Only SUPER_ADMIN may edit another user's number. Both return an updated profile. Keep the edited user's cache separate from the signed-in administrator's profile.
* GET /auth/me/avatar returns avatarSvg. PUT the same path with avatarSvg and queueVisibilityConfirmed. DELETE clears the avatar. Both mutations return a profile. Limit UTF-8 bytes with `new TextEncoder().encode(svg).length <= 32768`. Accept only svg, g, circle, ellipse, rect, path, line, polyline, polygon and title with safe attributes. Scripts, styles, handlers, links, external references and declarations are rejected.
* Default visibility confirmation to false. Before opt-in show **Your avatar will appear beside your first name to people who can see your floor queue.** A private avatar remains private until explicitly saved with confirmation. Refresh the dashboard after a save or deletion.
* Read avatarSvg only from top-level queueEntries when firstName is visible. Use a safe image source such as a Blob URL and revoke it on cleanup. Avoid injecting SVG markup into the DOM. Nested room queues and occupant information omit avatars. Use ticketNumber as the queue row key and name fallback. Queue entries do not contain userId or username.

## 6. Failure handling and acceptance checks

Use the problem response's code when present. Validation failures may contain only detail. Keep a generic fallback. A 401 can trigger the shared refresh flow. For 403, refresh profile permissions and remove restricted data from view.

| Business code | UI response |
|---|---|
| ACTIVE_RESERVATION_ALREADY_EXISTS | Load the existing active card. |
| RESERVATION_EXPIRED, INVALID_RESERVATION_STATE, MAINTENANCE_CONFLICT | Refresh the reservation and room before offering another action. |
| RESTROOM_OUT_OF_SERVICE, RESTROOM_NOT_FOUND | Clear the stale selection and offer eligible alternatives. |
| MEMBERSHIP_ALREADY_ACTIVE, MEMBERSHIP_ALREADY_RESOLVED | Refresh the profile or pending list. |
| INVALID_ORGANIZATION_CODE, DUPLICATE_ORGANIZATION_CODE, DUPLICATE_FLOOR_NUMBER, INVALID_FLOOR_ADMIN | Keep form values and flag the relevant field. |
| TICKET_NOT_FOUND, FEEDBACK_NOT_FOUND | Close the stale detail and reload its list. |
| INVALID_AVATAR | Preserve the saved image and show the SVG restrictions. |

Before shipping, exercise these cases against the backend and update fixtures under `frontend/src/mocks`.

- Register without an organization, join without a team, approve and create a team. Check that the primary team stays unchanged.
- Scan a busy room on another floor. Confirm that the ticket waits for that exact room and a main-stream READY alert appears while viewing a third floor.
- Switch floors rapidly, reconnect and sign out. Verify that late updates cannot replace another floor's dashboard or another user's data.
- Compare a scoped counter with its filtered list. Verify that an unrelated manager cannot check out a reservation.
- Repeat a checkout against the old ticket and verify that the newly promoted ticket remains READY.
- Save privately, opt in and delete an avatar. Check both the initial SSE payload and normal dashboard after each action.
