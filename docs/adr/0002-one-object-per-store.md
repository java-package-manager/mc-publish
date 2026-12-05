# 0002. One object for each store, named by its key

Status: accepted

`mc-publish.jsonc` is an object whose keys name stores and whose values configure them. A store's type is its
`"type"`, else its key, so the common case (one project per store) needs no `"type"`, and a second project on
the same store is a second key with a `"type"`. The command line names stores by the same keys.

There are no settings shared between stores (such as one `"gameVersions"` for all): each store writes versions,
loaders and platforms its own way (Hangar takes ranges per platform, Modrinth exact versions and loaders,
CurseForge names it resolves to IDs), so a shared value would be translated differently by each, and a store's
object read alone would not say what it gets.

Tokens are never in the file, as in jpm-publish: they come from the environment. The variables MCReleaser reads
(`MODRINTH_TOKEN`, `HANGAR_KEY`, …) work, so a project moving from MCReleaser keeps its secrets.

Every key a store takes is in `mc-publish.schema.json`, and unknown keys are errors, so a typo is reported
instead of silently publishing without it. A test checks the schema against the keys the code takes.

Hangar's channel is looked up when it is not set, since a project names its channels itself (up to five besides
Release) and marks pre-release channels with the Unstable flag. Hangar lists channels only in its internal API
(`/api/internal/channels/<project>`, public without a key); when that fails, releases still go to Release, and a
pre-release fails the store with a request to set `"channel"`.
