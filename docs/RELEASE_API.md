# LooQ organization API

[Frontend changes for API 1.2.0 (Persian)](FRONTEND_SYNC_FA.md) · [OpenAPI JSON](looq-openapi.json)

Use GET /restrooms/nearest?grouped=true for available and alternatives. The default response remains an ordered array.

Paths are relative to `/api/v1`. See `/v3/api-docs` for generated OpenAPI. Use bearer authentication as described in [the API guide](FRONTEND_API_GUIDE.md). Existing auth, refresh, password, extension, reservation lookup and preference calls retain their methods. Organization, floor, team, ticket and restroom IDs are numbers. User and reservation IDs are strings.

## Registration and profile

POST /auth/register accepts the existing registration body plus optional organizationId or organizationCode, teamId and mobileNumber. If both organization identifiers are provided they must match. A team requires an organization. Without an organization the user can sign in to complete onboarding. With one, approval is required before booking.

GET /auth/me and profile mutations retain ID, FIRST_NAME, LAST_NAME, USERNAME, EMAIL, ROLE, ENABLED and MOBILE_NUMBER. Additional keys are organizationId, organizationName, teamId, teamName, unitNumber, floorId, floorName, floorNumber, membershipStatus, membershipReason, onboardingStatus, platformRole, floorAdminFloorIds, managedTeamIds and avatarSvg. Missing scalar details are null. Assignment lists default to []. Use platformRole (SUPER_ADMIN or USER) and both ID arrays independently. Legacy ROLE alone does not authorize platform operations. A teamless member has no profile floor. Dashboard requests default to the first floor by number when there is no primary team.

* Membership states are PENDING, ACTIVE and REJECTED. Onboarding states are ORGANIZATION_REQUIRED, PENDING_APPROVAL and COMPLETED. Refresh the profile after a decision or team creation.
* PUT /auth/me/mobile-number and PUT /admin/users/{id}/mobile-number return the profile with HTTP 200. Send `{"mobileNumber":"09123456789"}` or explicit null to remove. Empty strings are normalized only at registration. The second route requires SUPER_ADMIN.
* SUPER_ADMIN can POST /admin/users with role ADMIN for a new SUPER_ADMIN. GET /admin/users retains the legacy array unless page or size is supplied. PATCH /admin/users/{id} keeps its existing fields.

## Organization setup

| Method and path | Request and result |
|---|---|
| GET /organizations | Authenticated name and ID directory for onboarding |
| POST /tickets | name and code for a proposed organization. Returns id, name, code and status |
| GET /admin/tickets | SUPER_ADMIN page with optional status. Includes requesterUserId, requesterName, createdAt, name, code, id, reason and status |
| POST /admin/tickets/{id}/approve or /reject | SUPER_ADMIN, optional reason object. Approval creates the organization and activates the requester if they have no active membership |
| POST /organizations | SUPER_ADMIN sends name and code. Returns id, name and normalized code. Use 1–40 ASCII letters, digits, hyphens or underscores |
| GET and POST /organizations/{orgId}/floors | List floors or create with name and floorNumber as SUPER_ADMIN |
| GET and POST /organizations/{orgId}/teams | List teams with optional floorId or create with name, floorId and integer unitNumber as an active member. Creator manages the returned team and keeps their primary team |
| POST /organizations/{orgId}/members | Send teamId or null to request membership after login. Returns an empty 200 |
| GET /organizations/{orgId}/members | Page filtered by status, floorId and teamId. Items contain userId, firstName, lastName, username, organizationId, teamId, teamName, floorId, status and requestedAt |
| POST /organizations/{orgId}/members/{userId}/approve or /reject | Optional reason object. Scoped by team or its floor. Only SUPER_ADMIN resolves teamless requests |
| GET and PUT /organizations/{orgId}/floors/{floorId}/admins | GET for assigned admins or SUPER_ADMIN. PUT for SUPER_ADMIN replaces assignments with `{"userIds":["..."]}`. Send [] inside userIds to clear. Both return an array of userId, firstName, lastName and username |

Pages use zero-based page, size 1–100 (default 20), and return `{items,page,size,total}`. Filters and access scope apply before total. A new organization needs a floor before it can have teams or restrooms. If a team does not exist, request teamless membership and create the team after approval.

## Rooms, queues and events

* GET and POST /organizations/{orgId}/restrooms list (optional floorId) and create. GET and PUT /organizations/{orgId}/restrooms/{restroomId} read and replace details. Send floorId, teamId (null for shared), name, locationNumber, locationDescription, restroomType, accessible and enabled. New rooms start AVAILABLE. Floor admins manage assigned floors. Active bookings block room detail changes. For QR navigation read floorId from the GET result.
* PATCH /organizations/{orgId}/restrooms/{restroomId}/status accepts `{"status":"CLEANING"}`, AVAILABLE or OUT_OF_SERVICE. The legacy PATCH /admin/restrooms/{id}/status enforces the same scope.
* GET /restrooms/nearest accepts optional floorId, locationNumber and restroomPreference. Returns an array ordered by availability, same floor, floor distance and location distance. Items include room and floor details, accessible, locationDescription, estimatedWaitingSeconds and waitingTimeUncertain. An unknown end time gives a null estimate.
* POST /reservations accepts e.g. `{"floorId":2,"restroomId":7,"estimatedDurationMinutes":5,"restroomPreference":"ANY"}`. Omit restroomId for a general queue. Exact requests wait for that room. Responses include organizationId, floorId, teamId and requestedRestroomId alongside legacy fields.
* GET /dashboard accepts floorId. Responses include floorId, floorName, floorNumber and room location, accessibility and dedication. Keep GET /events open for personal events and optionally open GET /events?floorId=... for the selected floor. Both begin with DASHBOARD_UPDATED using the corresponding dashboard. On resyncRequired fetch that floor again. Reconnect after token refresh.
* GET /admin/reservations defaults to status IN_USE. Optional floorId and teamId narrow the page. Items sort by startedAt ascending and add teamName, userFirstName, userLastName and restroomName.
* POST /admin/reservations/{id}/manual-checkout or /force-complete requires `{"physicalVacancyConfirmed":true,"reason":"Physical inspection"}`. Confirm vacancy before sending. The result is a completed reservation. Repeating the operation returns a conflict.
* POST /reservations/{id}/feedback accepts rating (1–5), issueCategories (up to 20 strings, each up to 60 characters) and comment (500 characters). Supply at least one. Only the owner may submit once after completion. GET /admin/feedback accepts floorId and paging. GET /admin/feedback/{id} uses the reservation ID. Reports omit names and account details.

## Avatar privacy

GET /auth/me/avatar returns avatarSvg. PUT /auth/me/avatar saves `{"avatarSvg":"<svg><circle r='5'/></svg>","queueVisibilityConfirmed":true}`. DELETE /auth/me/avatar clears it. Both mutations return a profile. Show this notice before opting in.

> Your avatar will appear beside your first name to people who can see your floor queue. You can remove it or save it privately at any time.

Omit queueVisibilityConfirmed or set it false for a private save. Existing private avatars remain private. Limit input to 32 KiB of UTF-8 SVG. Invalid SVG returns HTTP 400 with INVALID_AVATAR. Render only top-level queueEntries[].avatarSvg when present. Nested queues and occupants contain no avatars. Keep the existing ticket-number fallback.

## Upgrade notes

V5 preserves V1–V4 and their data, places existing users, rooms and bookings on the Legacy organization’s Main floor, assigns legacy administrators to that floor, and adds scoped assignment, membership, ticket and feedback tables. Primary teams remain unset. New partial unique indexes supplement the existing booking guards. A dedicated-room check and composite keys validate booking scope. No previous administrator is promoted automatically. For a new platform administrator use the existing bootstrap settings with an unused username when there is no SUPER_ADMIN. An existing username is left untouched.

The existing SMS outbox is written on READY when enabled. Compose passes APP_SMS_ENABLED, default false. The workspace .env enables it for Compose. A direct JVM launch needs the environment setting explicitly. Integration tests use a local mock gateway. Live deployment settings and delivery require separate verification.

Run the suite with RUN_POSTGRES_TESTS=true and Maven test using Docker for PostgreSQL 17. The optional LOOQ_DISPOSABLE_PG=true test mode uses a new random schema on a disposable loopback PostgreSQL instance at port 55439, database postgres, user QUEUE_TEST. Never point tests at a shared or production database.
