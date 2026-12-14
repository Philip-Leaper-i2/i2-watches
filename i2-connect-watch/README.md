# i2 Watches plug-in

An i2 Notebook web client plug-in for creating and managing watches: saved connector queries that the server re-runs
on a schedule, alerting you in Analyst's Notebook when the results change. The server side is the
[`i2-watch-scheduler`](../i2a-extensions/i2-watch-scheduler/) extension, which must also be deployed.

The **Watched Queries** command on the Collect tab, next to External Searches, opens a tool view with:

- **Your watches**: status, schedule and the latest run of each watch, with a filter.
- **Watch details**: the latest changes, settings and run history. **Open results** runs the query again as you
  through i2 Connect and adds the current results to the chart, so they are audited like any other search.
  You can edit, pause, resume or delete the watch.
- **New watch**: start from **your last query** (any connector query you ran in the last 10 minutes, including
  visual queries) or **a new query** (choose a connector and service, and fill in its parameters; seeded services
  take seeds from the selected chart items). Run a preview, then choose:
  - alert once when the results change, alert each time they change, or a daily summary at a time in your time zone
  - which changes count: new, edited or removed records
  - how many days to keep running

The results when you save the watch are its starting point.
While the tool view is open, the watch list and selected watch details refresh automatically every 15 seconds.
The ribbon bell turns red when you have unseen alerts; opening the affected watch marks its alerts as seen.

## Development

Use Node.js 22 or later.

- Copy `devproxy.example.json` to `devproxy.json` and configure the server for local development.
- `npm run dev` serves the plug-in and proxies to the i2 Analyze server in `devproxy.json`.
- `npm run build:compile` followed by `npm run build:copy` writes the production plug-in to `dist/` without formatting source.
- `npm run lint` checks the TypeScript.

The tool view is `public/toolview.html`, with its React code in `src/toolview/`. It calls the watch API at
`/api/services/watch/` and these i2 Analyze endpoints that the web client also uses, which are not part of the
documented REST API and might change:

- `GET /api/v1/jobs` for your last query
- `GET /api/v1/connectors` for connectors, services and their forms
- `POST /api/v1/connectors/{connector}/services/{service}/resultset` and `POST /api/v1/resultsets/{id}/markbyquery`
  to open results as a record group

## Deploying with analyze-deployment-tooling

1. `npm run build:compile` and `npm run build:copy`.
2. Copy `entrypoint.js`, `plugin.json`, `toolview.html`, `toolview.css`, `toolview.js` and
   `toolview.js.LICENSE.txt` from `dist/` to `i2a-plugins/i2-connect-watch/` in the tooling.
3. Make sure `configs/<config>/configuration/plugin-references.json` lists `i2-connect-watch`, then run
   `deploy -c <config>`.

See the [repository README](../README.md) for prerequisites, server configuration, database setup and security limitations.
