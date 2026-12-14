# i2-watch-scheduler

Server and API side of Watches (scheduled connector queries). An i2 Analyze scheduled task re-runs `ALWAYS` watches as
the watch owner, compares the results with the last run, and sends the owner an i2 alert when they change. For
`SESSION` watches, the authenticated web client performs checks through i2 Connect while it is open; the scheduled
task delivers resulting alerts. A servlet in the same jar gives the Watches web client plug-in (`i2-connect-watch`) an
API to create and manage watches.
See the [repository README](../../README.md) for build prerequisites and deployment.

## How it works

Every minute, `WatchScheduledTask`:

1. Claims due `ALWAYS` watches from `IS_PS.Watch` (status `ACTIVE`, `next_run_at` passed) by moving `next_run_at` to the
   next scheduled time: `schedule_minutes` later for `INTERVAL` watches, or the next `summary_time` in the watch's
   `time_zone` for `DAILY` watches. Only the run that moves the time runs the watch, so overlapping runs do not
   repeat it.
2. Marks `ALWAYS` watches past `expires_at` as `COMPLETE` instead of running them.
3. Calls the connector directly, as the i2 Connect gateway would: `POST <baseUrl><acquireUrl>` with
   `{"payload": <query_payload>}` and the `I2-Principal` and `I2-Display-Name` headers set to the owner.
   The service's `acquireUrl` is read from the connector's `/config`.
4. Fingerprints each returned entity and link: record ID plus a SHA-256 hash of its type, sorted properties
   (without excluded property types) and, for links, ends and direction.
5. On the first run, saves the fingerprints as the baseline without alerting. (Watches created in the web client
   get their baseline when they are saved.)
6. On later runs, counts new, edited and removed records. If any kind of change that the watch counts
   (`count_new`, `count_changed`, `count_removed`) is found, it creates an alert for `owner_user_id`.
7. Replaces the baseline, updates the run times and adds a row to `IS_PS.Watch_Run`, in one transaction.
   `INTERVAL` watches with the `UNTIL_CHANGE` stop rule become `COMPLETE` after they alert. A failed run is recorded
   in `last_error` and `IS_PS.Watch_Run`, and leaves the baseline unchanged.

### Session-mode watches

Set `connector.<connectorId>.executionMode=SESSION` for connectors that must run through the signed-in browser
session. These connectors do not need a server-side `baseUrl`. The web client polls for due watches, calls the
connector through i2 Connect, temporarily imports results into the active chart to read and fingerprint their
properties, then removes those records. The server validates the owner and session lease, compares fingerprints,
updates the baseline and queues any alert. `WatchScheduledTask` delivers queued alerts with retries.

Session monitoring runs only while the web client is open, signed in and able to poll. It requires a dedicated empty
chart; checks pause while the chart contains records, and also pause when the browser is closed, suspended, offline or
the user's session expires. Expired session watches are marked complete on the next authenticated session claim.
Alert delivery is at-least-once: a server crash after sending an alert but before recording it as sent can cause a
duplicate.

### Web client API

`WatchServlet` is registered with `@WebServlet` at `/api/services/watch/*`, so no `web.xml` change is needed. Every
request acts for the signed-in user, who can see and change only their own watches.

| Method and path | Purpose |
| --- | --- |
| `GET config` | Connectors enabled for watches, minimum interval and record limit |
| `GET watches` | The user's watches, each with its latest run |
| `GET alerts/unseen` | The number of alert runs the user has not seen |
| `GET watches/{id}` | One watch with its 20 most recent runs |
| `POST watches/{id}/seen` | Marks that watch's unseen alert runs as seen |
| `POST preview` | Runs a query as the user and returns the result count |
| `POST watches` | Validates and runs the query, then saves the watch with the results as its starting point |
| `POST session/claim` | Claims one due `SESSION` watch for the authenticated owner |
| `POST session/complete` | Saves session results, compares them with the baseline and queues an alert if needed |
| `POST session/fail` | Records a failed session check and releases its lease |
| `PATCH watches/{id}` | Updates settings (`name`, schedule, change counts, stop rule, or end date), pauses or resumes (`status`: `PAUSED` or `ACTIVE`) a watch |
| `DELETE watches/{id}` | Deletes a watch, its baseline and its history |

Requests other than `GET` and `DELETE` must send `Content-Type: application/json`. A watch stores its query twice:
`query_payload` with the connector's own type IDs, which the scheduled task sends, and `gateway_payload` with the
gateway's type IDs, which the plug-in uses to open the results through i2 Connect.

The web client can edit a watch's name, schedule, counted change types, stop rule and end date without changing its
saved connector query, service, seeds, baseline or run history. Changing a completed interval watch from `UNTIL_CHANGE`
to `CONTINUOUS` reactivates it if its latest run completed after alerting; its next check is scheduled normally.
PATCH settings are partial; `expiresAt` accepts an ISO-8601 timestamp or `null` to remove the end date.

### Limitations

- `ALWAYS` checks and previews bypass the i2 Connect gateway, so i2 Analyze does not audit them and applies no result
  security. The connector receives the owner's principal and display name, but not user groups or security
  permissions. `SESSION` checks and previews use i2 Connect through the signed-in web client.
- Opening results in the web client goes through i2 Connect as normal.
- `ALWAYS` mode supports only synchronous services (with an `acquireUrl`) that need no user authentication.
- `SESSION` checks trust results submitted by the signed-in web client; the server verifies the owner and lease but
  does not independently query the connector.
- `ALWAYS` mode has no authentication between i2 Analyze and the connector beyond network access. Do not use in
  production as is.
- Connector policies, per-record change details, relative date ranges and pausing after repeated failures are not part
  of this version.

## Files

| File | Purpose |
| --- | --- |
| `i2a-extensions/i2-watch-scheduler/` | The extension (Java 21) |
| `configuration/extension-references.example.json` | Example extension registration |
| `configuration/analyze-settings.properties.example` | `CustomTaskScheduler.WatchRunner.*` schedule |
| `configuration/watch-scheduler.properties.example` | Connector modes, excluded properties and limits |
| `configuration/database-scripts/watch_sqlserver.sql` | `IS_PS.Watch`, `IS_PS.Watch_Baseline`, `IS_PS.Watch_Run` (including alert seen state) and `IS_PS.Watch_Alert_Outbox` (SQL Server) |

## Deploying

1. Back up the Information Store and apply `configuration/database-scripts/watch_sqlserver.sql` using your normal
   database procedure. The script can be run repeatedly, adds missing columns to an existing `IS_PS.Watch` table,
   and grants `i2analyze_role` (the role the i2 Analyze server connects with) access to the `IS_PS` schema.

2. Configure connectors in `watch-scheduler.properties`. `ALWAYS` connectors need a server-reachable `baseUrl`;
   `SESSION` connectors use the signed-in web client. Only configured connectors can be watched; the key is the
   gateway connector ID.

3. Stage the source, plug-in and configuration and deploy using the instructions in the
   [repository README](../../README.md). ADT builds the extension with Maven and adds
   `target/i2-watch-scheduler-0.1.0.jar` to Liberty.

The task logs to the Liberty log and to `i2_Scheduler.log`.

## Creating a watch with SQL

Watches are normally created in the web client. To create one with SQL: `owner_user_id` is the i2 Analyze user ID
(`IS_Core.Users.user_id`), which receives the alert. The user must have logged in at least once. `owner_principal` is
the user name the connector sees. They are the same only in `UserIdentityCompatibilityMode`.

```sql
INSERT INTO IS_PS.Watch (name, owner_user_id, owner_principal, owner_display_name,
                         connector_id, service_id, query_payload, schedule_minutes, stop_rule)
SELECT N'People starting A', user_id, user_name, display_name,
       N'i2-connectors-ibase', N'0', N'{"conditions":[{"id":"0","value":"A"}]}', 5, 'CONTINUOUS'
FROM IS_Core.Users WHERE user_name = 'Jenny';
```

`query_payload` is the `payload` object of an i2 Connect acquire request: `conditions` (`id` and `value`, as in the
service's client config), `seeds` for seeded services, or `visualQuery`.

To see an alert without changing the source data, remove a record from the baseline after the first run and make
the watch due:

```sql
DELETE TOP (1) FROM IS_PS.Watch_Baseline WHERE watch_id = '<id>';
UPDATE IS_PS.Watch SET next_run_at = NULL WHERE id = '<id>';
```

## Building and testing

```sh
cd i2a-extensions/i2-watch-scheduler
mvn package
```

The matching licensed i2 Analyze jars must be available to Maven. The deployment tooling installs its jars into
its own Maven repository; see the [repository README](../../README.md).
