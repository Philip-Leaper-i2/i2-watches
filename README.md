# i2 Watches

Watches monitors saved i2 Connect queries for changes and alerts their owners. This repository contains:

- `i2-connect-watch/`: the Analyst's Notebook web client plug-in.
- `i2a-extensions/i2-watch-scheduler/`: the Java scheduler and web API.
- `configuration/`: SQL Server migration and example deployment configuration.

The existing analyze-deployment-tooling installation remains separate. These components were developed against i2
Analyze 4.4.9; compatibility with other versions and database platforms has not been verified.

## Important limitations

`ALWAYS` mode contacts connectors directly as the watch owner, bypassing gateway auditing and result security, and
has no connector authentication beyond network access. **Do not use it in production as is.** `SESSION` mode
uses the signed-in client and monitors only while the client is open and able to poll; it requires a dedicated empty
chart. See the [scheduler README](i2a-extensions/i2-watch-scheduler/README.md) for details and further limitations.

## Prerequisites and build

- Java 21 and Maven, plus the licensed i2 Analyze 4.4.9 `disco-api` and `disco-utils` artifacts available to Maven.
  The deployment tooling installs its i2 Analyze jars into its own Maven repository; a separate Maven environment
  must be configured with the matching licensed artifacts. They are not included here.
- Node.js 22 or later, npm, and access to the organization's npm CodeArtifact repository.
- An existing compatible analyze-deployment-tooling installation and SQL Server Information Store for deployment.

Configure Maven and npm to resolve dependencies through the organization's AWS CodeArtifact repositories. The
committed npm lockfile currently contains public-registry URLs; configure or regenerate it against the approved
registry and verify actual requests before relying on a clean install in an organizational environment.
Do not commit registry credentials.

Build and test the Java extension from `i2a-extensions/i2-watch-scheduler/` with `mvn clean test package`.
The sibling parent POM provides the dependency versions used by the standalone build; the deployment toolkit uses
its own generated parent when the extension source is staged there.

In `i2-connect-watch/`, install dependencies using the approved registry, then run `npm run lint`,
`npm run build:compile` and `npm run build:copy`. These last two commands populate `dist/` without running the
formatting step in `npm run build`. For the development proxy, copy `devproxy.example.json` to `devproxy.json` and
configure the server locally.

## Manual deployment

Back up the Information Store and review the SQL migration before applying it using your normal database procedure.
`configuration/database-scripts/watch_sqlserver.sql` is designed to be repeatable and grants the
`i2analyze_role` access to the `IS_PS` schema. It does not configure other database engines.

In the deployment toolkit:

1. Copy the scheduler's `pom.xml` and `src/` into `i2a-extensions/i2-watch-scheduler/`. Keep the toolkit's own
   `i2a-extensions/pom.xml`; do not overwrite its generated parent. Merge the entry shown in
   `configuration/extension-references.example.json` into the target configuration's
   `configuration/extension-references.json`, preserving existing extensions.
2. Copy the built plug-in `dist/` contents to `i2a-plugins/i2-connect-watch/`. Merge the entry in
   `configuration/plugin-references.example.json` into the target configuration's
   `configuration/plugin-references.json`, preserving existing plug-ins.
3. Configure `configuration/watch-scheduler.properties` using the example and your connector IDs and URLs; merge
   the two scheduler settings from `configuration/analyze-settings.properties.example` into the target
   `configuration/analyze-settings.properties`. Do not replace unrelated configuration.
4. Run `scripts/deploy` from the deployment toolkit, selecting the intended configuration as needed. Check the
   deployment output, server health, and the Watches UI after reloading the browser.

The example JSON files describe entries to merge, not complete replacements for an existing configuration.
Do not commit the resulting environment-specific files or credentials to this repository.

## CI

No CI pipeline is provided yet. CircleCI needs organization-approved orb and AWS CodeArtifact access, including
access to the licensed i2 Analyze Maven artifacts, before a build can be configured and verified. Request any
required AWS account access through a PR to `aws-roles-ci`. A future pipeline should run language-appropriate
linting and tests, ingest JUnit results, and fail when tests fail.

## Publishing

Review the contents, rights and intended license before publishing. Generated artifacts, local dependencies and
environment-specific configuration are excluded from Git. Create a GitHub repository with the desired visibility,
add it as a remote and push the local branch using your normal GitHub workflow.
