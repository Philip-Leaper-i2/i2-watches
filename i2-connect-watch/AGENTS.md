# AGENTS.md — i2 Notebook web client plug-in

Guidance for AI coding assistants (Claude Code, Cursor, Copilot, etc.) working in **this plug-in
project**, built with `@i2analyze/notebook-sdk`. Follow this over habits from other SDKs.

Docs: https://i2group.github.io/notebook-sdk/ · API reference: https://i2group.github.io/notebook-sdk/api/
Full machine-readable bundle for context: https://i2group.github.io/notebook-sdk/llms-full.txt

## What this project is

A plug-in for the i2 Analyst's Notebook web client. It was scaffolded with
`create-notebook-plugin` — **do not re-scaffold or replace the project layout**; edit the existing
files. Structure:

- `public/plugin.json` — the manifest: identity (`pluginId`, `name`, `pluginVersion`),
  `entryPointUrl`, and CSP. Keep the `$schema` line for live validation.
- `src/entrypoint.ts` — runs on load: acquires the versioned API, registers capabilities
  (commands, tool views), then calls `api.initializationComplete()`.
- (with-toolview template) `src/` React app rendered inside the tool view iframe.

## Rules and patterns

- **Requested API version is a minimum, not "your SDK version":**
  `await notebook.getEntryPointApi(pluginId, '<major.minor>')`. The `major.minor` you pass is the
  **minimum API version the plug-in needs from the deployed i2 Notebook backend** — the call asks the
  server "do you support at least this version?" and rejects if the server is older (or if `pluginId`
  is absent from the manifest). Pick the **lowest** version that covers the APIs you use — lower runs
  on more i2 Analyze servers; raise it only when you adopt a newer API. It can't exceed the installed
  SDK's API version. The scaffold's default (e.g. `1.3`) is a deliberate compatibility floor — **don't
  bump it to match the SDK.** Keep `pluginId` identical in code and `plugin.json`.
- **Always call `api.initializationComplete()`** once capabilities are registered, or the plug-in
  never finishes loading.
- **Commands:** create with `api.commands.createCommand({...})`, then *surface* into UI locations
  (e.g. `api.commands.applicationRibbon.homeTab.surfaceCommands(cmd)`; also `chartPopupMenu`). The
  same command can be surfaced in multiple places. Choose `type` (`'unscoped'`, `'records'`, …) to
  match the execution context.
- **Command enablement:** gate it in `onSurface` via events rather than leaving buttons always-on.
  Subscribe with `eventApi.addEventListener('recordscontextchange', cb, { dispatchNow: true, signal })`
  — `dispatchNow` runs the callback immediately; forwarding `signal` auto-unsubscribes on unsurface.
- **Reading data:** iterate `record.itemType.propertyTypes`, read via `record.getProperty(pt)`, and
  **check `record.isValueUnfetched(value)` before use** — values load lazily. Collections are
  `data.IReadOnlyCollection<T>` (`.size`, `.firstOrDefault(undefined)`), not arrays.
- **Changing data:** never mutate model objects directly. Use `api.runTrackedMutations(...)` for data
  changes (undoable; return `{ type: 'commit' }` or `{ type: 'rollback' }`) and
  `api.runUntrackedMutations(...)` for view-only changes like selection or untracked style.
- **Types:** import from `@i2analyze/notebook-sdk` (`commands`, `data`, `records`, `chart`, `schema`,
  `dialog`, `toolview`, `visual`, …); prefer these over `any`.

## Dev / build / deploy

- `npm run dev` — dev server + plug-in proxy (edit `devproxy.json` to point at your i2 Analyze server).
- `npm run build` — production bundle into `dist/`.
- Deploy: copy `dist/` into the server's
  `toolkit/configuration/fragments/opal-services/plugins/<plugin>/`, then
  `setup -t stopLiberty && setup -t deployLiberty && setup -t startLiberty` (every Liberty node in HA).

## Footguns

- ❌ Guessing the API version, or letting `plugin.json` `pluginId` drift from the code id.
- ❌ Forgetting `api.initializationComplete()`.
- ❌ Reading a property without an `isValueUnfetched` check.
- ❌ Using tracked mutations for selection-only changes, or mutating model objects outside a mutation callback.
- ❌ Leaving commands always-enabled instead of gating in `onSurface`.
- ⚠️ Check a member's `@i2since` tag in the API reference — it names the API version that introduced
  it, which is the minimum version your plug-in must request (see above) if you use it. The public
  API is a single stable surface; there are no `@beta`/`@alpha` tiers.

When unsure, prefer the API reference and guide above (or the `llms-full.txt` bundle) over memory.
