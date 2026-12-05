---
"jpm-mc-publish": minor
---

Features of Minotaur and hangar-publish-plugin: loaders, Minecraft versions and Hangar platforms are found in the module (paper-api, velocity-api, … and plugin.yml, paper-plugin.yml, velocity-plugin.json) when not given; Modrinth's `"body"` and Hangar's `"page"` and `"pages"` sync project pages from Markdown files, also alone with `--sync-only`; Modrinth and GitHub take `"additionalFiles"`; Modrinth dependencies take a version number with their project; a Hangar platform can be an object with its own jar (`"file"`, `"module"` or `"url"`) and dependencies; `"optional": true` keeps a store's failure out of the exit code
