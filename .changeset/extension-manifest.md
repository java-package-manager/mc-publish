---
"jpm-mc-publish": minor
---

Declares itself as jpm's ADR 0023 describes (id `java-package-manager/mc-publish`): `jpm mc-publish` also answers the `publish` alias, so `jpm publish` runs it together with maven-publish, and `jpm changeset publish` publishes released plugins without a separate workflow step. jpm runs `jpm build --bundle` before it, so mc-publish no longer builds itself and `--no-build` and `--bundle` are gone (a module with `"package": "bundle"` still publishes its bundle jar). `--module <name>` for a module without an `mc-publish.jsonc` now does nothing instead of failing. Needs the jpm that supports the `"extension"` manifest.
