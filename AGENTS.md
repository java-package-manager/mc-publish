# AGENTS.md

Facts for AI agents working on mc-publish (`jpm mc-publish`). Reasons are in [CONTRIBUTING.md](CONTRIBUTING.md)
and [docs/adr](docs/adr).

## Commands

| What                                                                                   | Command                                                        |
| -------------------------------------------------------------------------------------- | -------------------------------------------------------------- |
| Checks (jpm-format's formatting and lint, changesets), then the tests, as CI runs them | `jpm check`                                                    |
| Tests                                                                                  | `jpm test`                                                     |
| Format                                                                                 | `jpm format`                                                   |
| Changeset for a change                                                                 | `jpm changeset`                                                |
| Dry run on a project                                                                   | `JPM_EXE=jpm JPM_PROJECT_DIR=<project> jpm start -- --dry-run` |

## Where things live

- `src/dev/jpm/mcpublish/Main.java`: the command, module selection, and the loop over stores.
- `Config.java`: mc-publish.jsonc. `Store.java`: what every store shares (tokens, titles, changelogs).
- One class per store: `Modrinth`, `Hangar`, `VoxelShop`, `CurseForge` (also BukkitDev), `GitHub`.
- `Http.java`: JSON and multipart over the JDK's client. `GameVersions.java`: Minecraft version ranges.
- `mc-publish.schema.json`: the schema of mc-publish.jsonc. `test/dev/jpm/mcpublish/McPublishTest.java`: tests.

## Rules that must not be broken

- No dependencies besides jpm's client; no `//` or `/* */` comments (decisions go into `docs/adr`).
- A store's failure never stops the other stores (ADR 0003).
- A new key of a store goes into its `KEYS`, the schema and the README; the tests check all three.
- Do not push, tag, or file issues without being asked.

## Done means

`jpm check` passes, the README describes user-facing changes, a changeset describes them, and the commit message
says what changed and why.
