# jpm-mc-publish

## 0.2.0

### Minor Changes

- Features of Minotaur and hangar-publish-plugin: loaders, Minecraft versions and Hangar platforms are found in the module (paper-api, velocity-api, … and plugin.yml, paper-plugin.yml, velocity-plugin.json) when not given; Modrinth's `"body"` and Hangar's `"page"` and `"pages"` sync project pages from Markdown files, also alone with `--sync-only`; Modrinth and GitHub take `"additionalFiles"`; Modrinth dependencies take a version number with their project; a Hangar platform can be an object with its own jar (`"file"`, `"module"` or `"url"`) and dependencies; `"optional": true` keeps a store's failure out of the exit code

### Patch Changes

- Modrinth: slugs in `"project"` and in dependencies are looked up, since the API takes project IDs; Hangar: the JWT is sent as hangar-publish-plugin sends it

## 0.1.0

### Minor Changes

- `jpm mc-publish` uploads the jar of `jpm build` to Modrinth, Hangar, voxel.shop, CurseForge, BukkitDev and GitHub releases, configured with one object for each store in `mc-publish.jsonc`. A store that fails does not stop the others.
