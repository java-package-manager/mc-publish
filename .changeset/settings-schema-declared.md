---
"jpm-mc-publish": minor
---

Declares `mc-publish.schema.json` as the schema of `mc-publish.jsonc` (jpm ADR 0026), so editors that ask jpm 0.26.0 or newer use it without a `"$schema"` line. Needs jpm 0.26.0.

`jpm check` validates every `mc-publish.jsonc` (the check `mc-publish:config`, also `jpm mc-publish --check-config`): offline, without a build or tokens, it reports each problem with its file and line, not only the first. It reads the files with the same code as publishing, which now also refuses what the check finds before anything is uploaded: placeholders other than `{version}` and `{module}`, Minecraft version ranges that go backwards or have no release at an end, a page's Markdown file that does not exist, a Hangar platform's `"module"` that is no module, a `"repository"` that is not owner/name, an `"api"` that is no http(s) URL and common keys of the wrong type.
