# Frontend Handoff: Optional Mobile Number and Turn SMS

Reviewed: 2026-12-06. These are required frontend changes for the already-deployed backend APIs. The frontend forms have not been implemented as part of this backend change.

Related references: [API contract](FRONTEND_API_GUIDE.md) and [business guide](FRONTEND_BUSINESS_GUIDE.md).

## 1. Scope

Add an optional mobile number to public registration, the current user's account-edit screen, and administrator user editing. Persist the number through the APIs below, display the saved number from the server and allow it to be removed.

The number is used for a supplemental turn-ready SMS. Registration and reservations must continue to work without it. Do not assign the sample number from documentation to any account.

## 2. Exact contracts

All paths are relative to `/api/v1`. Protected requests use `Authorization: Bearer <accessToken>` and JSON bodies use `Content-Type: application/json`.

### Registration: existing POST /auth/register

Add the optional **mobileNumber** field to the existing request:

```json
{
  "firstName": "Sara",
  "lastName": "Ahmadi",
  "username": "sara.ahmadi",
  "password": "ExamplePass123!",
  "confirmPassword": "ExamplePass123!",
  "email": null,
  "mobileNumber": "09123456789"
}
```

For no number, omit mobileNumber or send null/empty string. Existing registration requests without it remain valid. Successful registration returns **201** and the public User response; it does not log the user in.

### Own number: new PUT /auth/me/mobile-number

Authenticated user, no user ID parameter:

```json
{ "mobileNumber": "09123456789" }
```

To remove the number:

```json
{ "mobileNumber": null }
```

Empty string also clears it. Prefer explicit null on removal. This is a replacement operation: a missing mobileNumber field also binds as null and clears the value. Do not call this endpoint with an unrelated or empty form payload.

Success: **200 User**, not 204. No password, confirmation password or current password is needed. It does not change account role or invalidate session tokens.

### Administrator edit: new PUT /admin/users/{id}/mobile-number

ADMIN only. id is the target user's UUID, not username. Same request body and clear behavior as the own-number endpoint. Success: **200 User**.

The existing **PATCH /admin/users/{id} does not accept mobileNumber**. Do not add it to that PATCH and assume it was saved. Use the dedicated PUT.

Similarly, the current **POST /admin/users does not accept mobileNumber**. If the administrator create-user screen includes the field, first create the account, then use its returned ID for the dedicated PUT. If the second operation fails, the account already exists: show the partial result and allow retrying only the mobile update; do not recreate the account.

### User response field: MOBILE_NUMBER

Registration, GET /auth/me, admin create/edit/disable and mobile-update responses include the nullable uppercase field. GET /admin/users list entries also include it.

```json
{
  "ID": "11111111-1111-4111-8111-111111111111",
  "FIRST_NAME": "Sara",
  "LAST_NAME": "Ahmadi",
  "USERNAME": "sara.ahmadi",
  "EMAIL": null,
  "ROLE": "USER",
  "ENABLED": 1,
  "MOBILE_NUMBER": "09123456789"
}
```

No saved number is represented as null. Treat an absent field in older cached data as null too. Request key is **mobileNumber**; response key is **MOBILE_NUMBER**. Do not mix these names.

## 3. Frontend models and API layer

Extend the raw User response type with `MOBILE_NUMBER?: string | null`. Extend the application's normalized User model with `mobileNumber: string | null`. Map the field in every user adapter, including the shared `toUser` mapper and administrator list adapter where applicable.

```ts
type MobileNumber = string | null;

type MobileUpdateRequest = {
  mobileNumber: MobileNumber;
};

// In the existing raw -> normalized user adapter:
const mobileNumber = raw.MOBILE_NUMBER ?? null;

// API helpers; use the existing shared authenticated HTTP client.
const updateOwnMobile = (body: MobileUpdateRequest) =>
  http.put<RawUser>('/auth/me/mobile-number', body);

const updateUserMobile = (id: string, body: MobileUpdateRequest) =>
  http.put<RawUser>(
    `/admin/users/${encodeURIComponent(id)}/mobile-number`, body,
  );
```

RawUser/http above stand for the frontend's existing types and client. Normalize successful responses through the same adapter used for login profile loading. Do not construct a User from the JWT: it contains no mobile number or role claim.

## 4. Validation and input behavior

- Optional: an empty input is valid.
- When supplied, accept exactly **11 ASCII digits**, starting with **09**: `^09[0-9]{9}$`.
- Use a string throughout. Never parse as a number, which would lose the leading zero.
- Use `type="tel"`, `inputMode="tel"`, `autoComplete="tel"`, and preferably LTR input direction within the RTL form.
- Trim UI input before submitting. If supporting Persian/Arabic digits, explicitly convert them to ASCII first. The backend does not perform that conversion.
- The backend does not accept +98, spaces, hyphens or parentheses as a nonempty number. Either show an inline validation error or perform an intentional, documented normalization before submission.
- Converting empty UI input to null is recommended for editing; registration can omit it.
- A matching format does not prove that the number belongs to the account owner. There is currently no phone OTP verification endpoint.

Suggested copy:

| Location | Persian text |
|---|---|
| Label | شماره موبایل (اختیاری) |
| Example placeholder | 09xxxxxxxxx |
| Helper | در صورت ثبت شماره، امکان اطلاع‌رسانی پیامکی هنگام رسیدن نوبت فراهم می‌شود. |
| Invalid input | شماره موبایل باید ۱۱ رقم و با ۰۹ شروع شود. |
| Save success | شماره موبایل ذخیره شد. |
| Clear success | شماره موبایل حذف شد. |

Do not promise that an SMS was sent when saving the number: saving contact information and delivery are separate events.

## 5. Registration screen changes

1. Add optional mobileNumber to form initial values, validation schema and TypeScript request type.
2. Render the optional field and helper without changing required-name/password rules.
3. Ensure the registration API adapter actually forwards the field; adding only a UI input will not persist it.
4. Blank input must not block submission. Send no number rather than a sample/default phone.
5. Continue the existing registration -> login flow; registration does not return tokens.
6. Handle 400 validation errors using the existing generic fallback; a field-level server error map is not guaranteed.

## 6. Account/profile edit changes

1. Load the initial number from GET /auth/me -> MOBILE_NUMBER -> normalized mobileNumber.
2. Show empty input for null. Do not invent a separate GET-mobile endpoint.
3. Add a dedicated save operation that sends PUT /auth/me/mobile-number only when intended.
4. Let the user clear the input and save null. Consider a clear confirmation if consistent with existing UI conventions.
5. Disable duplicate saves and show pending/error state. Do not clear the displayed saved value if the request fails.
6. After success, update the current-user/session cache from the returned User and invalidate any other profile queries.
7. Prefer a separate mobile save control if the account page's other sections change passwords. Password change still invalidates tokens; mobile update does not.

## 7. Administrator user-edit changes

1. Read MOBILE_NUMBER from the user-list result and prefill the edit dialog.
2. Add the optional mobile input using the same validation/normalization as registration.
3. Send changed name/enabled fields using existing PATCH /admin/users/{id}; send changed mobile using the dedicated PUT.
4. The two endpoints are **not one atomic save**. If using a single Save button, track which request succeeded. On partial failure explain which fields were saved, refresh the target user/list and retry only the failed part.
5. Avoid PATCHing enabled when its value has not changed: the existing backend increments token version whenever enabled is supplied, even if unchanged. A phone-only edit should not unnecessarily invalidate sessions.
6. Never display success until the corresponding PUT completes. Handle target-user 404 and ADMIN permission 403.
7. After success refresh the admin user list and edit state; if editing the signed-in user, also update their session/profile cache.
8. Do not display mobile numbers on public restroom cards, public queues, wall displays or QR routes.

## 8. Error handling

| Situation | Backend behavior | Frontend behavior |
|---|---|---|
| Bad number format | 400 validation ProblemDetail | Show inline format error/fallback |
| Missing/expired access token | 401 | Existing coordinated refresh/login handling |
| USER calls admin endpoint | 403 ACCESS_DENIED | Reject action; do not keep retrying |
| Target UUID missing | 404 USER_NOT_FOUND | Reload list/close stale dialog |
| Successful replacement | 200 User | Update user cache from server response |
| Transport error after PUT | Outcome uncertain | Fetch profile/list to reconcile before claiming failure or success |

The current validation response may only contain `detail: "Invalid request fields"`; do not depend on a specific INVALID_MOBILE_NUMBER code or an errors[] map. Repeating an identical mobile replacement does not send an SMS, but resynchronization is still preferable after ambiguous network failures.

## 9. SMS behavior the UI must reflect

- SMS is supplemental to dashboard/SSE. Users without a number retain the complete reservation flow.
- A valid READY transition queues a Persian turn reminder for the account's number when integration is enabled.
- The reminder includes the ticket number and asks the user to confirm entry before the existing deadline. It does not extend that deadline or confirm entry automatically.
- Adding/updating a phone after a turn was already skipped does not retroactively send that old notification. It applies to future turn events.
- Updating a number does not rewrite an already-created outbox message's destination snapshot. Do not promise that an in-flight notification switches to the new number.
- Requests accepted by the gateway are not handset-delivery confirmations. There is no delivery-status API for the frontend in this release.
- No frontend call to the SMS gateway is needed or permitted by this architecture. The backend owns gateway credentials and sending. Never bundle a gateway token in VITE_* variables.
- Keep SSE notifications and resynchronization working. An SMS can be delayed; the server's current reservation state remains authoritative.

**Current activation blocker:** the supplied gateway returned 401 with `SECURITY_TOKEN_IS_NOT_PROVIDED_OR_NOT_VALID`. Real delivery is disabled until the operator provides its required security header/token. Do not label the feature as guaranteed live delivery yet. Phone capture/editing is available independently.

## 10. Repository touchpoints

Frontend repository: `http://192.168.16.102:3000/h.sarlak/LooQ`.

Review these existing areas (exact feature-local filenames may vary):

| Area | Expected change |
|---|---|
| `src/config/endpoints.ts` | Add own/admin mobile-update endpoint definitions |
| Shared raw/normalized User types and `toUser` adapter | Add nullable mobile field |
| Registration types, validation and API adapter | Add optional request mobileNumber |
| `src/pages/SignUpPage` and its form components | Optional input/helper/error |
| `src/pages/AccountPage` and profile components | Load/save/clear own number |
| `src/pages/AdminUsersPage` and edit dialog | Display/edit target user's number |
| User/session query cache | Update normalized user after successful save |
| Mock user database, mock registration/admin handlers and routes | Mirror optional field, response casing, PUT endpoints, permissions and null-clear behavior |

The production pipeline already builds the frontend with VITE_USE_MOCK_API=false and VITE_API_BASE_URL=/api/v1. Preserve those values. Backend integration changes are already in the backend repository; this handoff does not itself modify the frontend repository.

## 11. Acceptance checklist

- Register with no phone, null, empty string and a valid phone; only the valid nonempty phone is saved as a number.
- Reject malformed phone without removing the leading zero or bypassing other registration validation.
- Reload the account page and see the saved number from the backend.
- Save a different number; reload and verify persistence.
- Clear the number; reload and see an empty field/null model.
- ADMIN edits another user's number; USER cannot use that admin endpoint.
- Phone-only admin edit does not send an unnecessary enabled patch.
- Combined admin edits report partial failure accurately; retries do not duplicate user creation.
- No phone appears on public queues/wall display, in URLs, analytics events or frontend diagnostic logs.
- Both real-API and mock-mode contracts use camelCase request mobileNumber and uppercase response MOBILE_NUMBER.
- No frontend direct request to the SMS gateway or exposed gateway credential.
- SMS remains described as supplemental, and its pending gateway authorization is not presented as confirmed delivery.

All phone values in examples are illustrative. Do not send a real SMS during frontend tests unless a specific recipient and test have been authorized.
