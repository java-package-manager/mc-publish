# Contributing to mc-publish

mc-publish is the `jpm mc-publish` extension. [AGENTS.md](AGENTS.md) has the same facts for AI agents.

## Build, test, run

It needs jpm and a JDK 21.

```sh
jpm check     # the checks (jpm-format's formatting and lint, changesets), then the tests, as CI runs them
jpm format    # format the sources with jpm-format
jpm build
JPM_EXE=jpm JPM_PROJECT_DIR=/path/to/a/plugin jpm start -- --dry-run
```

The tests run every store against a local HTTP server; nothing reaches a real store. To try a real upload
without publishing, use a store's staging server where it has one (Modrinth:
`"api": "https://staging-api.modrinth.com"`).

## Rules for the code

- No dependencies besides jpm's client (`dev.jpm:jpm-api`, from `https://repo.thenextlvl.net`).
- No `//` or `/* */` comments ([docs/adr/0001](docs/adr/0001-decisions-live-in-adrs.md)). Decisions go
  into [docs/adr](docs/adr); Javadoc is fine.
- Projects are read through jpm's protocol, never by parsing `project.jsonc`.
- A new store is a subclass of `Store` with its `KEYS`, a case in `Store.of` and `Store.keys`, a definition in
  `mc-publish.schema.json`, and an example in the README; the tests check that they agree.
- No stability before 1.0: options and settings may change in any release, with no deprecation period.

## Workflow and releases

- Each change that users notice comes with a changeset (`jpm changeset`); `jpm check` fails without one.
- Once merged into `main`, CI keeps a *Version* pull request with the new version and `CHANGELOG.md`. Merging
  it tags the commit (jpm builds extensions from source, so the tag is the release) and creates a GitHub
  release with `mc-publish.schema.json`, for its stable URL.
