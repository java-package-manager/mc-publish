# mc-publish

`jpm mc-publish` for [jpm](https://github.com/java-package-manager/jpm): uploads the jar of `jpm build` to the
Minecraft plugin stores you choose, in one command:

- [Modrinth](https://modrinth.com)
- [Hangar](https://hangar.papermc.io) (PaperMC)
- [voxel.shop](https://voxel.shop) (formerly Polymart)
- [CurseForge](https://www.curseforge.com/minecraft/bukkit-plugins), and [BukkitDev](https://dev.bukkit.org)
- [GitHub releases](https://docs.github.com/en/repositories/releasing-projects-on-github)

Each store is tried whatever happened to the others: when one refuses the upload (or its configuration is wrong),
the rest are still published, and `jpm mc-publish` reports every outcome and exits with 1 at the end.

The uploads follow [MCReleaser](https://github.com/HSGamer/MCReleaser)'s, configured in a file instead of
environment variables, with what the Gradle plugins of Modrinth ([Minotaur](https://github.com/modrinth/minotaur)) and
Hangar ([hangar-publish-plugin](https://github.com/HangarMC/hangar-publish-plugin)) add: loaders and versions found
in the project, synced project pages, more files, and a jar for each Hangar platform. It is a jpm extension: its
`project.jsonc` declares the command `jpm mc-publish`, which also answers `jpm publish` (with every other extension
on that alias, such as [maven-publish](https://github.com/java-package-manager/maven-publish)), and it reads the
project through jpm's protocol (`jpm api`). Its one dependency is jpm's client, `dev.jpm:jpm-api`.

## Install

In the plugin's project (pinned in `project.lock`, so CI needs no other step):

```sh
jpm add github:java-package-manager/mc-publish
```

It publishes the project that declares it, so it cannot be installed globally or run with `jpm x`. Installing it needs
jpm 0.36.0 or newer.

## Use

```sh
jpm mc-publish                  # build, then publish to every store in mc-publish.jsonc
jpm mc-publish modrinth hangar  # only these stores
jpm mc-publish --dry-run        # check the configuration and show what each store would get
jpm mc-publish --sync-only      # only update the project pages from README.md and co.
jpm publish                     # the same as jpm mc-publish, together with every other extension on publish
```

jpm runs `jpm build --bundle` before either. `jpm publish` takes the options below but no store names, since they
are arguments of `jpm mc-publish` alone. `jpm publish --module <name>` for a module without an `mc-publish.jsonc`
does nothing (and says nothing), so the other extensions on `publish` handle it. When none of them has anything to
do, jpm exits 3 (nothing to do), which `jpm changeset publish` takes as "do not tag this module". mc-publish never
exits 3 itself.

```
store                    A store's name in mc-publish.jsonc. Without one: every store
--module <name>          Publish only this module (repeatable); default: every module with an mc-publish.jsonc
--dry-run                Check the configuration and show what would be uploaded, without uploading
--file <path>            Upload this file instead of the jar of jpm build
--changelog <text>       The changelog (default: this version's entry in CHANGELOG.md)
--changelog-file <path>  Read the changelog from this Markdown file
--sync-only              Only sync the project pages (Modrinth's "body", Hangar's "page" and "pages")
--check-config           Only check mc-publish.jsonc, offline and without tokens (jpm check runs it)
```

What is uploaded:

- **The jar**: `dist/<name>-<version>.jar` from `jpm build --bundle`, which jpm runs first. A plugin that ships
  its dependencies is a flat bundle: with `"package": "bundle"` in `project.jsonc`, `jpm mc-publish` uploads
  `dist/<name>-<version>-bundle.jar` instead.
- **The version**: `"version"` from `project.jsonc`. Versions with `snapshot`, `alpha` or `dev` in them are
  published as alphas (voxel.shop: snapshots), those with `beta`, `rc` or `pre` as betas, the others as releases,
  unless the store's configuration says otherwise.
- **The changelog**: `--changelog`, else this version's entry in the module's `CHANGELOG.md` (the section under
  `## <version>`, as [jpm-changeset](https://github.com/java-package-manager/jpm-changeset) writes it), else none.
  voxel.shop gets it as HTML, the others as Markdown.

In a workspace, each module with an `mc-publish.jsonc` next to its `project.jsonc` is published.

### Loaders and versions

Loaders, Minecraft versions and Hangar platforms that a store's object does not give are taken from the module,
as Minotaur takes them from the Gradle plugins:

- the API it compiles against, and its version: `io.papermc.paper:paper-api` `1.21.4-R0.1-SNAPSHOT` gives the
  loader `paper`, Minecraft `1.21.4` and the Hangar platform `paper`. The same goes for jpm-paperweight
  (`ext:paperweight/server`), `folia-api`, `purpur-api`, `spigot-api`, `bukkit`, `velocity-api` (Hangar's `velocity`
  with its version, such as `3.4`), `waterfall-api`, `bungeecord-api` and `spongeapi`;
- its descriptors in the resources: `paper-plugin.yml` (`paper`), `plugin.yml` (`bukkit`, unless an API says more),
  `folia-supported: true` in either (`folia`), `velocity-plugin.json` (`velocity`) and `bungee.yml` (`bungeecord`).

The Minecraft version found is the one the API is built for; a plugin that runs on more gives `"gameVersions"`.
`--dry-run` shows what was found.

## Configuration

`mc-publish.jsonc` next to `project.jsonc` has one object for each store, by name. A store's type is its name, so
`"modrinth": { ... }` publishes to Modrinth; any other name needs a `"type"`, which allows two projects on one
store. For completion and checks in IntelliJ (with or without the [jpm plugin](https://github.com/java-package-manager/jpm-intellij)),
VS Code and other editors, add the schema. With jpm 0.26.0 or newer, the jpm plugin finds it without the line, since
mc-publish declares it as the schema of `mc-publish.jsonc`:

```jsonc
{
  "$schema": "https://github.com/java-package-manager/mc-publish/releases/latest/download/mc-publish.schema.json",
  "modrinth": { "project": "my-plugin", "loaders": ["paper", "folia"], "gameVersions": ["1.21.4"] },
  "hangar": { "project": "MyPlugin", "platforms": { "paper": ["1.21-1.21.4"] } }
}
```

Every store also takes:

| Key           |                                                                                                                   |
| ------------- | ----------------------------------------------------------------------------------------------------------------- |
| `"type"`      | The store's type when its name is not one: `modrinth`, `hangar`, `voxelshop`, `curseforge`, `bukkitdev`, `github` |
| `"enabled"`   | `false` leaves the store out, unless it is named on the command line                                              |
| `"optional"`  | `true`: when the store fails, the run still succeeds (as Minotaur's `failSilently`); the failure is reported      |
| `"name"`      | The version's title; `{version}` and `{module}` are filled in (default: the version)                              |
| `"changelog"` | A changelog for this store only                                                                                   |
| `"token"`     | The environment variable with the token, if not the usual one (see [Tokens](#tokens))                             |
| `"api"`       | The store's API URL, for a staging server or a mirror                                                             |

`jpm check` checks every `mc-publish.jsonc` of the project (the check `mc-publish:config`, when mc-publish is among the
project's `"extensions"`; jpm runs checks of a project's extensions only): it reads them with the code that publishes, so it
finds what publishing would refuse, but without a build, a token or the network, and it reports every problem with its
file and line, not only the first. That is unknown keys and stores, values of the wrong type, missing project IDs,
ranges of Minecraft versions that go backwards or name no release, placeholders other than `{version}` and `{module}`,
the Markdown files of pages that do not exist, a Hangar platform's `"module"` that is no module of the project, and
loaders, versions or platforms that are neither given nor found in the module. Whether a version exists on a store,
or a token works, only publishing can tell. A project without an `mc-publish.jsonc` passes.

Minecraft versions in `"gameVersions"` can be exact (`"1.21.4"`), `"latest"` (the latest release), ranges
(`"1.20.6..1.21.4"`, both ends included) or wildcards (`"1.21.x"`); Modrinth and CurseForge get the exact
versions, from Mojang's version list.

### Modrinth

```jsonc
{
  "modrinth": {
    "project": "my-plugin",                        // the project's slug or ID
    "loaders": ["paper", "purpur", "folia"],       // default: found in the module
    "gameVersions": ["1.20.6..latest"],            // default: found in the module
    "name": "My Plugin {version}",
    "versionType": "release",                      // release, beta or alpha (default: from the version)
    "featured": true,
    "dependencies": [
      { "project": "luckperms", "type": "optional" },     // required (default), optional, incompatible or embedded
      { "project": "sodium", "version": "mc1.19.3-0.4.8" } // a version of a project, by its number
    ],
    "additionalFiles": ["dist/{module}-{version}-sources.jar"], // more files, next to the jar
    "body": "README.md"                            // sync the project's description from this file
  }
}
```

A plugin that compiles against paper-api needs only `{ "modrinth": { "project": "my-plugin" } }` (see
[Loaders and versions](#loaders-and-versions)). Slugs are looked up, as Modrinth's API takes IDs; a dependency
with only `"version"` takes the version's ID.

`"body"` replaces the project's description after the version is published (or with `--sync-only`), as
Minotaur's `modrinthSyncBody` does: what is between `<!-- modrinth_exclude.start -->` and
`<!-- modrinth_exclude.end -->` is left out, and so is what is between `<!-- store_exclude.start -->` and
`<!-- store_exclude.end -->` (for every store). A description cannot be restored once replaced: check it with
`--dry-run` first.

Token: a [personal access token](https://modrinth.com/settings/pats) with the _Create versions_ scope (and _Write
projects_ for `"body"`), in `MODRINTH_TOKEN`. To try it first, use the staging server:
`"api": "https://staging-api.modrinth.com"`.

### Hangar

```jsonc
{
  "hangar": {
    "project": "MyPlugin",                         // the project's slug
    "channel": "Release",                          // default: looked up, see below
    "platforms": {                                 // each platform the jar runs on, with its versions
      "paper": ["1.20.6-1.21.4"],
      "velocity": ["3.4"]
    },
    "dependencies": [                              // on every platform
      { "name": "Vault", "required": false, "externalUrl": "https://github.com/MilkBowl/Vault" }
    ],
    "page": "README.md",                           // sync the main page from this file
    "pages": { "Commands": "docs/commands.md" }    // and other pages, by their path on Hangar
  }
}
```

Without `"platforms"`, the platforms and their versions are found in the module (see
[Loaders and versions](#loaders-and-versions)); for one platform, `"platform": "paper"` with
`"gameVersions": [...]` is the same as `"platforms"`.

A platform can also be an object, with its own jar and dependencies, as with hangar-publish-plugin: the module's
jar for Paper, another module's for Velocity, and a download link for Waterfall:

```jsonc
{
  "hangar": {
    "project": "MyPlugin",
    "platforms": {
      "paper": {
        "versions": ["1.21-1.21.4"],               // default: found in the module
        "dependencies": [{ "name": "LuckPerms" }]  // only on Paper, besides "dependencies"
      },
      "velocity": { "versions": ["3.4"], "module": "velocity" }, // the jar of jpm build of the workspace module "velocity"
      "waterfall": { "versions": ["1.21"], "url": "https://example.com/my-plugin-{version}.jar" }
    }
  }
}
```

Without `"channel"`, the channel is looked up among the project's channels when publishing: releases go to
`Release` (or the first channel that is not unstable), and pre-releases (versions with `snapshot`, `alpha`, `dev`,
`beta`, `rc` or `pre`) to a channel with _Unstable_ checked, preferably one named like the pre-release (`Beta` for
`1.0.0-beta.1`). Hangar creates only `Release`: a project that publishes pre-releases needs an unstable channel, or
the store fails rather than publishing a pre-release as stable.

Hangar takes only the versions it lists for a platform (see `https://hangar.papermc.io/api/v1/platforms/PAPER/versions`),
and resolves ranges (`"1.20.6-1.21.4"`) and wildcards (`"1.21.x"`) against that list itself; `latest` is the newest
version Hangar lists for the platform, which can be behind Mojang's.

`"file"` takes a jar by its path instead. `"page"` and `"pages"` replace those pages after the version is
published (or with `--sync-only`); the pages must exist on Hangar. What is between `<!-- hangar_exclude.start -->`
and `<!-- hangar_exclude.end -->`, or `<!-- store_exclude.start -->` and `<!-- store_exclude.end -->`, is left out.

Token: an [API key](https://hangar.papermc.io/auth/settings/api-keys) with the _create_version_ permission (and
_edit_page_ for pages), in `HANGAR_KEY`.

### voxel.shop

```jsonc
{
  "voxelshop": {
    "resource": "1234",                            // the resource's ID
    "tag": "release",                              // release, beta or snapshot (default: from the version)
    "name": "My Plugin {version}"
  }
}
```

Token: an API key from voxel.shop, in `VOXELSHOP_KEY` (`POLYMART_KEY` is read too).

### CurseForge and BukkitDev

```jsonc
{
  "curseforge": {
    "project": "123456",                           // the project's numeric ID
    "gameVersions": ["1.21.x"],                    // names as CurseForge lists them, or IDs (default: found in the module)
    "loaders": ["Bukkit", "Paper"],
    "java": 21,
    "releaseType": "release",                      // release, beta or alpha (default: from the version)
    "relations": [
      { "slug": "vault", "type": "requiredDependency" }
    ]
  },
  "bukkitdev": {                                   // the same API on dev.bukkit.org
    "project": "654321",
    "gameVersions": ["1.21.4"]
  }
}
```

`"environments"` (`["Server"]`) and `"manual": true` (release by hand once approved) are optional. Token: an
[API token](https://legacy.curseforge.com/account/api-tokens) in `CURSEFORGE_TOKEN`; BukkitDev's from
[dev.bukkit.org](https://dev.bukkit.org/account/api-tokens), in `MC_PUBLISH_BUKKITDEV_TOKEN`.

### GitHub releases

```jsonc
{
  "github": {
    "repository": "me/my-plugin",                  // default: GITHUB_REPOSITORY, set in GitHub Actions
    "tag": "{version}",                            // the release's tag (default: the tag of jpm changeset publish)
    "draft": false,
    "prerelease": false,                           // default: true for versions that are not releases
    "additionalFiles": ["dist/{module}-{version}-sources.jar"] // more assets
  }
}
```

The jar is attached to the tag's release, which is created with the changelog as its notes when there is none. A tag
that does not exist yet is created on `GITHUB_SHA` (in GitHub Actions, the commit the workflow runs on). The tag is
the one `jpm changeset publish` gives the version (`1.2.0`, or `plugin@1.2.0` in a workspace of several modules), so
[changeset-action](https://github.com/java-package-manager/changeset-action) finds the release and adds to it
rather than making a second one.
Token: `GITHUB_TOKEN` (in Actions, `${{ github.token }}` with `contents: write`).

### Two projects on one store

```jsonc
{
  "modrinth": { "project": "my-plugin", "loaders": ["paper"], "gameVersions": ["1.21.4"] },
  "modrinth-legacy": {
    "type": "modrinth",
    "project": "my-plugin-legacy",
    "loaders": ["spigot"],
    "gameVersions": ["1.8.8"],
    "token": "MODRINTH_LEGACY_TOKEN"
  }
}
```

## Tokens

Tokens never go in `mc-publish.jsonc`; they come from the environment. For a store, the first that is set of:

1. the variable named in its `"token"`;
2. `MC_PUBLISH_<STORE>_TOKEN`, with the store's name upper-cased and other characters as `_`
   (`MC_PUBLISH_MODRINTH_LEGACY_TOKEN`);
3. the store's usual variable: `MODRINTH_TOKEN`, `HANGAR_KEY`, `VOXELSHOP_KEY`, `CURSEFORGE_TOKEN` or `GITHUB_TOKEN`,
   as MCReleaser reads them.

## GitHub Actions

[setup-jpm](https://github.com/java-package-manager/setup-jpm) installs jpm and the project's extensions; then one
step publishes everywhere. This workflow publishes each GitHub release that is published:

```yaml
name: Publish

on:
  release:
    types: [published]

permissions:
  contents: write   # attaches the jar to the release (the "github" store)

jobs:
  publish:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v7

      - uses: java-package-manager/setup-jpm@v1
        with:
          java: "21"

      - name: Publish to the plugin stores
        run: jpm mc-publish
        env:
          GITHUB_TOKEN: ${{ github.token }}
          MODRINTH_TOKEN: ${{ secrets.MODRINTH_TOKEN }}
          HANGAR_KEY: ${{ secrets.HANGAR_KEY }}
          VOXELSHOP_KEY: ${{ secrets.VOXELSHOP_KEY }}
          CURSEFORGE_TOKEN: ${{ secrets.CURSEFORGE_TOKEN }}
```

Add the tokens under _Settings → Secrets and variables → Actions_. When a store fails, the step fails after
trying every other store, and its log says which one and why; `jpm mc-publish <store>` publishes only that one again.

### With jpm-changeset

With [jpm-changeset](https://github.com/java-package-manager/jpm-changeset) and
[changeset-action](https://github.com/java-package-manager/changeset-action), a merged _Version_ pull request writes
the release's `CHANGELOG.md` entry, which becomes the stores' changelog. changeset-action runs
`jpm changeset publish`, which runs `jpm publish --module <name>` for every released module and tags it, so
mc-publish needs no step of its own; the tokens go to the changeset-action step:

```yaml
name: Release

on:
  push:
    branches: [main]

permissions:
  contents: write
  pull-requests: write

jobs:
  release:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v7
        with:
          fetch-depth: 0

      - uses: java-package-manager/changeset-action@v1
        env:
          GITHUB_TOKEN: ${{ github.token }}
          MODRINTH_TOKEN: ${{ secrets.MODRINTH_TOKEN }}
          HANGAR_KEY: ${{ secrets.HANGAR_KEY }}
```

## Developing

```sh
jpm check     # the checks (jpm-format's formatting and lint, every change has a changeset), then the tests
jpm format    # format the sources with jpm-format
jpm changeset # describe a change for the changelog
jpm build
JPM_EXE=jpm JPM_PROJECT_DIR=/path/to/a/plugin jpm start -- --dry-run
```

The sources have no `//` or `/* */` comments: decisions go into [docs/adr](docs/adr), explanations into Javadoc.
`mc-publish.schema.json` must list exactly the keys each store takes; a test checks it.

## Releasing

Releases come from changesets: `jpm changeset` adds one to a pull request, and once merged, CI keeps a
_Version_ pull request with the new version and `CHANGELOG.md`. Merging it tags the commit and creates a GitHub
release with `mc-publish.schema.json`, for its stable URL. jpm installs extensions from their Git source, so the
tag is the release: `jpm add github:java-package-manager/mc-publish` installs the newest tag.

## License

MIT, see [LICENSE](LICENSE).
