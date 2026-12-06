# Frontend Changes: Queue and Occupant First Names

Updated: 2026-12-06

Display each waiting user's first name in queue rows and the current occupant's first name on occupied restroom cards. The backend returns both values from `APP_USER.FIRST_NAME` through the existing endpoints. JSON keys follow the dashboard's camelCase convention: use `firstName` and `occupantFirstName`.

## 1. Update response models

Add these properties to the existing frontend interfaces. Keep all existing fields:

```ts
interface QueueEntry {
  // Existing fields remain unchanged.
  firstName: string | null;
}

interface RoomView {
  // Existing fields remain unchanged.
  occupantFirstName: string | null;
}
```

Treat missing fields as `null` when working with older cached responses or mocks. Update response validators, API adapters, fixtures, and cached-data mappings to preserve the new fields.

## 2. Affected endpoints

All paths below are relative to `/api/v1`.

| Endpoint | Added response fields |
|---|---|
| `GET /dashboard` | `queueEntries[].firstName`, `restrooms[].queueEntries[].firstName`, `restrooms[].occupantFirstName` |
| `GET /restrooms` | `[].queueEntries[].firstName`, `[].occupantFirstName` |
| `GET /restrooms/{id}` | `queueEntries[].firstName`, `occupantFirstName` |
| `GET /restrooms/{id}/queue` | `[].firstName` |

No request changes or additional API calls are required to retrieve names.

## 3. Update queue rows

Use `entry.firstName` as the user's display name in both the global queue and each restroom's queue. Fall back to `ticketNumber` if the name is missing, null, or blank.

```ts
const queueDisplayName = entry.firstName?.trim() || entry.ticketNumber;
```

Keep `ticketNumber` for ticket identification and matching against `activeReservation.ticketNumber`. First names can repeat and must not be used as list keys or identifiers. Queue order, position, and waiting-time behavior remain unchanged. An `ANY` entry can appear in both restroom queues.

## 4. Update restroom cards

Show the occupant's name only when `restroomStatus === "OCCUPIED"`. For an occupied room with no name, use the application's localized equivalent of "Name unavailable".

```ts
const occupantDisplayName =
  room.restroomStatus === "OCCUPIED"
    ? room.occupantFirstName?.trim() || t("restroom.nameUnavailable")
    : null;
```

`occupantFirstName` is `null` for `AVAILABLE`, `RESERVED`, `CLEANING`, and `OUT_OF_SERVICE`. A `READY` reservation does not indicate physical entry. Clear the previous occupant's name when the room leaves `OCCUPIED`, including when the next user receives a `READY` reservation. Continue displaying the name during overtime while the room remains occupied.

## 5. Response example

This excerpt shows the relevant fields of a `RoomView`; other existing fields are omitted:

```json
{
  "restroomId": 1,
  "restroomStatus": "OCCUPIED",
  "occupantFirstName": "Ali",
  "queueEntries": [
    {
      "ticketNumber": "RQ-1043",
      "firstName": "Sara",
      "restroomPreference": "IRANIAN",
      "queuePosition": 1,
      "estimatedWaitingSeconds": 120,
      "waitingTimeUncertain": false
    }
  ]
}
```

## 6. Keep names synchronized

The initial SSE `DASHBOARD_UPDATED` event uses the same dashboard model and includes the new fields. Reservation and restroom change event payloads do not include these names; refresh the dashboard using the existing event-handling flow. Also refresh after reconnecting or receiving `resyncRequired`.

Replace the affected queue and room state with the latest response so that a previous occupant's name does not persist after exit.

## 7. Frontend acceptance checks

- Global and per-restroom queues display `firstName`, with the ticket number as fallback.
- Duplicate first names remain separate tickets; `ANY` entries display correctly in both compatible queues.
- A `RESERVED` room does not show an occupant name before entry.
- Starting a reservation displays the occupant's first name; overtime preserves it.
- Completion or forced completion clears the previous name, including when another reservation becomes `READY` immediately.
- Missing, null, and blank names render the expected fallback without errors.
- SSE updates, reconnects, and dashboard refreshes update both queue names and occupant names.
- Unicode names render correctly as text.
