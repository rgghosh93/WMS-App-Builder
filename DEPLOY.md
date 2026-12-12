# Deploying to Render

The WMS runs on [Render](https://render.com) as two environments, each a web service with its own PostgreSQL database.
Both are described in [`render.yaml`](render.yaml), so Render creates them in one go.

| Environment | Runs branch | What it is | Database |
| --- | --- | --- | --- |
| `wms-base` | `main` | The base WMS as shipped. Deploys once CI passes. | `wms-base-db`, empty |
| `wms-builder` | `builder` | Where the App Builder's changes go. | `wms-builder-db`, with the demo warehouse |

Each web service is one Docker image ([`Dockerfile`](Dockerfile)): the React app is built and packed into the Spring Boot
server, which serves both the screens and `/api` at one address. Database changes run by themselves when a service starts
(Flyway).

## How changes flow

```
you ──push──► main ──CI passes──► wms-base deploys
                │
                └─ Sync builder workflow: merge main into builder, test it on PostgreSQL
                       ├─ fine ─────► push builder ──► wms-builder deploys
                       └─ clash or tests fail ─► pull request "Bring base changes into builder"; nothing deploys
App Builder ──push──► builder ──► wms-builder deploys
approved builder change ──pull request──► main
```

- **CI** ([`.github/workflows/ci.yml`](.github/workflows/ci.yml)) runs the frontend tests, the backend tests on H2 and
  again on a real PostgreSQL 17, and builds the Docker image, for every push and pull request.
- **Sync builder** ([`.github/workflows/sync-builder.yml`](.github/workflows/sync-builder.yml)) keeps `builder` up to date
  with `main`. The first time it runs, it creates `builder` as a copy of `main`.
- **Migrations on builder** are numbered from `V1000__…`, so they never clash with base ones (`V31__…` and on). The builder
  service allows base migrations that come later to be applied after them (`SPRING_FLYWAY_OUT_OF_ORDER=true`).
- **Starting builder over:** reset the `builder` branch to `main` and force-push it, then in Render delete and recreate
  `wms-builder-db` (or restore it from a backup). The demo warehouse loads again into the empty database.

## First-time setup

These steps are yours: they need your accounts and payment details.

1. **GitHub settings.** In the repository, Settings › Actions › General › Workflow permissions: choose
   *Read and write permissions* and tick *Allow GitHub Actions to create and approve pull requests*. The sync workflow
   needs both.
2. **Create the `builder` branch** by running the *Sync builder* workflow once (Actions › Sync builder › Run workflow), or
   by pushing to `main`. Render needs the branch to exist.
3. **Render account.** Sign up at render.com and connect your GitHub account. Choose a workspace plan: Hobby works for
   one person; Pro if others need to see the dashboard.
4. **Create the Blueprint.** New › Blueprint › choose this repository. Render reads `render.yaml` and shows two
   databases and two web services. It asks for one value:
   - `WMS_DEMO_PIN` (wms-builder): the PIN of the demo device users `PICKER1` and `PICKER2`, 4 to 12 digits.

   Apply it. The first deploy builds the image, which takes several minutes.
5. **Make the first administrator, for each environment.** Open the service's address (shown in Render, like
   `https://wms-base-xxxx.onrender.com`). The desktop asks for the first administrator and a **setup key**. The key is
   `WMS_SETUP_KEY` in the service's Environment tab in Render. It is needed only this once; after that, everyone signs in
   with a user ID and password. Add users under Administration.
6. **Devices** use the same address with `/rf`, and pack stations `/pack`.

## The App Builder on wms-builder

The App Builder is switched on in **wms-builder** only (`WMS_BUILDER_ENABLED=true` there); in wms-base its page is hidden and
its API refuses every request. wms-builder runs from [`Dockerfile.builder`](Dockerfile.builder), which adds git, a full Java
JDK and Node so the agent can work on the code and run its checks, and keeps each change request's copy of the code on a
10 GB disk.

- Change requests start from `builder` on GitHub. **Accept** merges a change into `builder` and pushes it, which redeploys
  wms-builder with it: the App Builder is unavailable for a few minutes while it does.
- **Previews** run inside wms-builder, one at a time, and are opened through **wms-preview**: a small free service of its
  own ([`gateway/Gateway.java`](gateway/Gateway.java), [`Dockerfile.gateway`](Dockerfile.gateway)) that passes everything
  on to the preview over Render's private network. The App Builder's **Open** link is signed for that preview and lasts
  12 hours. wms-preview has a web address of its own, so a preview's screens, which run the agent's code, can never act as
  you on the App Builder. A preview starts with the demo warehouse (wms-builder's PostgreSQL data can't be copied into
  one) and you sign in with the user and password the App Builder shows. **Make test data** works inside it as it does
  locally. wms-preview is free, so it sleeps when unused: the first page after a while takes up to a minute.
- If Render gives wms-preview a web address other than `https://wms-preview.onrender.com`, set `WMS_PREVIEW_GATEWAY_URL` on
  wms-builder to the one it got. A preview takes about 600 MB beside the server and the agent's builds; if wms-builder
  restarts for lack of memory while one runs, move it to a plan with more.
- The agent's builds and checks run code it wrote, so they get none of the service's secrets: not the Claude key, the
  GitHub token or the database's settings. Only git is given the GitHub token, as a header.

### Setting it up

1. **Claude API key.** At console.anthropic.com › API keys, create a key for wms-builder.
2. **GitHub token.** At github.com › Settings › Developer settings › Fine-grained tokens, create a token for this
   repository only, with **Contents: Read and write**. Give it an expiry date and note it.
3. **Protect `main`.** In the repository's Settings › Branches, add a rule for `main`: require a pull request and passing
   checks. The token can write to any branch, so this is what keeps the App Builder from changing `main` directly.
4. **In Render,** once this is on `main` the Blueprint syncs and wms-builder gets the new settings. Render asks for values
   it hasn't got only when a Blueprint is first created, so open wms-builder › Environment and add `ANTHROPIC_API_KEY` and
   `WMS_BUILDER_GITHUB_TOKEN` there yourself. Never put them in the repository.
5. Give people the **Use the App Builder** permission through a role, and developers **See how the App Builder works**
   too. Administrators have both.

### Size

The agent's checks build and test the WMS beside the running server. On the Standard plan (2 GB) the server keeps 40% of
the memory and each build or test process a quarter; if wms-builder runs out of memory while the agent runs the checks,
move it to the Pro plan (4 GB) by changing its `plan:` in `render.yaml`.

## The marketplace (wms-marketplace)

A site of its own, apart from any WMS, where R&D signs in and sees the change requests of every customer environment and
their final summaries. It runs `main` once CI passes, with a small PostgreSQL of its own. It only reads from the
environments: each one serves its change requests at `/api/marketplace/changes` to whoever has its `WMS_MARKETPLACE_KEY`,
and serves nothing without one.

### Setting it up

1. Sync the Blueprint: it creates `wms-marketplace` and `wms-marketplace-db`, and gives wms-builder a `WMS_MARKETPLACE_KEY`.
2. Open wms-marketplace, and make the first administrator with `MARKETPLACE_SETUP_KEY` from its Environment tab.
3. Choose **Add environment**: the customer, a name, the environment's address (`https://wms-builder.onrender.com`) and
   its `WMS_MARKETPLACE_KEY` from wms-builder's Environment tab. It is read straight away, and every 15 minutes after.
4. Add the rest of R&D under **Administrators**.
5. Set `ANTHROPIC_API_KEY` on wms-marketplace. Claude groups the accepted change requests of every environment into
   features on the **Features** dashboard: by the problem they solve, in each area of the WMS. New ones are grouped each
   time an environment is read: one Claude call per change request.

For another customer environment, set a `WMS_MARKETPLACE_KEY` of at least 20 characters on it and add it the same way.

## Costs

With the plans in `render.yaml`: two Standard web services (2 GB memory each, $25 a month each), a 10 GB disk for wms-builder (about $2.50 a month), a Basic 1 GB database
for base and a Basic 256 MB one for builder (about $20 and $6 a month), plus storage at about $0.30 per GB a month and
the workspace plan. The marketplace adds a Starter web service (about $7 a month) and a Basic 256 MB database (about $6
a month). Change `plan:` in `render.yaml` to resize. Check render.com/pricing for current prices.

## Settings

| Variable | Where | What |
| --- | --- | --- |
| `SPRING_PROFILES_ACTIVE` | both | `postgres,cloud` |
| `WMS_DB_HOST`, `WMS_DB_PORT`, `WMS_DB_NAME`, `WMS_DB_USER`, `WMS_DB_PASSWORD` | both | From the service's database. `WMS_DB_URL` can be given instead of the parts. |
| `WMS_SETUP_KEY` | both | Generated. Lets the first administrator be made from a browser; at least 20 characters. |
| `WMS_DEMO_DATA` | builder | `true` loads the demo warehouse into an empty database. |
| `WMS_DEMO_PIN` | builder | PIN of the demo device users. |
| `SPRING_FLYWAY_OUT_OF_ORDER` | builder | `true`, for the builder's own migrations. |
| `WMS_DB_POOL` | both | Most database connections a service opens (10 unless set). |
| `WMS_BUILDER_ENABLED` | builder | `true` switches the App Builder on. Never set it on wms-base. |
| `WMS_BUILDER_SOURCE`, `WMS_BUILDER_BASE_BRANCH`, `WMS_BUILDER_ACCEPT_BRANCH` | builder | The repository changes start from, and the branch they start from and are accepted into (`builder`). |
| `WMS_BUILDER_WORKDIR` | builder | Where change requests' copies of the code are kept: the disk. |
| `ANTHROPIC_API_KEY` | builder | The Claude API key. Secret. |
| `WMS_BUILDER_GITHUB_TOKEN` | builder | A token that can read and write the repository's contents. Secret. |
| `WMS_TIME_ZONE` | both | The warehouse's time zone, like `America/New_York`: when its days begin for the dashboards. Render's servers run on UTC, so set it. |
| `WMS_MARKETPLACE_KEY` | builder | Generated. The marketplace reads this environment's change requests with it; at least 20 characters. Without one, nothing can be read. |
| `WMS_INTEGRATION_KEY` | both | Generated. Other systems send orders and ASNs to `/api/integration` with it; at least 20 characters. Without one, that API is closed. |
| `PORT` | both | Set by Render. |
| `MARKETPLACE_DB_HOST`, `MARKETPLACE_DB_PORT`, `MARKETPLACE_DB_NAME`, `MARKETPLACE_DB_USER`, `MARKETPLACE_DB_PASSWORD` | marketplace | From its database. `MARKETPLACE_DB_URL` can be given instead of the parts. |
| `MARKETPLACE_SETUP_KEY` | marketplace | Generated. Lets the first administrator be made from a browser; at least 20 characters. |
| `ANTHROPIC_API_KEY` | marketplace | The Claude API key it groups change requests into features with. Secret. Without it, the Features dashboard stays empty. |
| `MARKETPLACE_GROUPING_MODEL` | marketplace | The model that groups them (`claude-opus-5-5` unless set). |
| `MARKETPLACE_SYNC_MINUTES` | marketplace | How often every environment is read again (15 unless set). |

## Running the image yourself

```bash
docker build -t wms .
docker run -p 8080:8080 -e SPRING_PROFILES_ACTIVE=postgres,cloud \
  -e WMS_DB_URL=jdbc:postgresql://host:5432/wms -e WMS_DB_USER=wms -e WMS_DB_PASSWORD=… \
  -e WMS_SETUP_KEY=a-long-random-key-of-20-or-more wms
```
