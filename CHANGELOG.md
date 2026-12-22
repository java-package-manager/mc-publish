# jpm-mc-publish

## 0.8.0

### Minor Changes

- mc-publish works only in a project that declares it: `jpm add -g` and `jpm x` refuse it (`"scope": "project"`). Installing it needs jpm 0.36.0 or newer

### Patch Changes

- Build using java 25

## 0.7.0

### Minor Changes

- Declares `mc-publish.schema.json` as the schema of `mc-publish.jsonc` (jpm ADR 0026), so editors that ask jpm 0.26.0 or newer use it without a `"$schema"` line. Needs jpm 0.26.0.
  
  `jpm check` validates every `mc-publish.jsonc` (the check `mc-publish:config`, also `jpm mc-publish --check-config`): offline, without a build or tokens, it reports each problem with its file and line, not only the first. It reads the files with the same code as publishing, which now also refuses what the check finds before anything is uploaded: placeholders other than `{version}` and `{module}`, Minecraft version ranges that go backwards or have no release at an end, a page's Markdown file that does not exist, a Hangar platform's `"module"` that is no module, a `"repository"` that is not owner/name, an `"api"` that is no http(s) URL and common keys of the wrong type.

## 0.6.0

### Minor Changes

- `-m` and `-n` work again for `--module` and `--dry-run`, on `jpm mc-publish` and on `jpm publish`; needs jpm 0.24.0

## 0.5.0

### Minor Changes

- GitHub releases use the tag jpm changeset publish gives the version (`plugin@1.2.0` in a workspace of several modules), so changeset-action adds to the release instead of making a second one

## 0.4.0

### Minor Changes

- Declares itself as jpm's ADR 0023 describes (id `java-package-manager/mc-publish`): `jpm mc-publish` also answers the `publish` alias, so `jpm publish` runs it together with maven-publish, and `jpm changeset publish` publishes released plugins without a separate workflow step. jpm runs `jpm build --bundle` before it, so mc-publish no longer builds itself and `--no-build` and `--bundle` are gone (a module with `"package": "bundle"` still publishes its bundle jar). `--module <name>` for a module without an `mc-publish.jsonc` now does nothing instead of failing. Needs the jpm that supports the `"extension"` manifest.

## 0.3.1

### Patch Changes

- GitHub releases: a tag that does not exist yet is created on `GITHUB_SHA`, the commit the workflow built, instead of wherever the default branch is when the release is created

## 0.3.0

### Minor Changes

- Hangar: without `"channel"`, the channel is looked up in the project's channels: releases go to Release (or the first channel that is not unstable), pre-releases to a channel flagged Unstable, preferably one named like the pre-release; a project without one fails the store instead of publishing a pre-release as stable

### Patch Changes

- Hangar: say what to change when Hangar refuses a version (a platform version Hangar does not list, with the ones it has; a dependency that is not a Hangar project; a version that already exists), and take `latest` from the versions Hangar lists for each platform instead of Mojang's manifest; the channel lookup also works for projects that are not public yet
  
  Modrinth: when Modrinth refuses the game versions, name the ones it does not list

## 0.2.0

### Minor Changes

- Features of Minotaur and hangar-publish-plugin: loaders, Minecraft versions and Hangar platforms are found in the module (paper-api, velocity-api, … and plugin.yml, paper-plugin.yml, velocity-plugin.json) when not given; Modrinth's `"body"` and Hangar's `"page"` and `"pages"` sync project pages from Markdown files, also alone with `--sync-only`; Modrinth and GitHub take `"additionalFiles"`; Modrinth dependencies take a version number with their project; a Hangar platform can be an object with its own jar (`"file"`, `"module"` or `"url"`) and dependencies; `"optional": true` keeps a store's failure out of the exit code

### Patch Changes

- Modrinth: slugs in `"project"` and in dependencies are looked up, since the API takes project IDs; Hangar: the JWT is sent as hangar-publish-plugin sends it

## 0.1.0

### Minor Changes

- `jpm mc-publish` uploads the jar of `jpm build` to Modrinth, Hangar, voxel.shop, CurseForge, BukkitDev and GitHub releases, configured with one object for each store in `mc-publish.jsonc`. A store that fails does not stop the others.
