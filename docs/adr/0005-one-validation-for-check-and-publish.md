# 0005. `jpm check` and publishing read mc-publish.jsonc with the same code

Status: accepted

jpm's ADR 0023 lets an extension add checks to `jpm check`; mc-publish adds `mc-publish:config`, which runs
`Main --check-config` and writes its problems to the file `JPM_CHECK_PROBLEMS` names. A check that validated the
configuration with code of its own would drift from what publishing accepts, and a release would fail on a
configuration that `jpm check` passed, or the other way round.

So there is one validation, and it reports instead of throwing: `Config` and every store's constructor give each
problem to a reporter. Publishing uses `Config.THROW`, which throws the first problem, so a store fails as it did and
the next one runs ([0003](0003-stores-fail-alone.md)); the check uses a list, so it goes on and reports every problem,
each with the file and the line of its key (from the parser's positions). A value of the wrong type is reported and
read as if it were not set, so the rest of the object is still checked. `Store.check(Release)` holds what depends on
the module but needs no network: loaders, versions and platforms that are neither given nor found in it, the Markdown
files of pages, a Hangar platform's `"module"`. Publishing runs it before it uploads anything (but not with
`--sync-only`, which needs none of it), and the check runs it for every store, leaving out what it finds on a line
that already has a problem of the store's object: a value of the wrong type is read as not set, and is then also
missing, but one mistake is reported once.

The check runs without a build, a token or the network: in CI it runs before the build and on pull requests, which
have no tokens. Missing tokens are therefore no problem, and neither are files that `jpm build` makes
(`"additionalFiles"`, a platform's `"file"`). Minecraft versions are checked by `GameVersions.problem`, which needs no
version list: whether a range goes backwards or has something other than a release at an end. Whether a version
exists on Mojang's list or on a store is left to publishing, which `expand` checks with the same method first.

`--check-config` is declared as an option of `jpm mc-publish`, though jpm does not check a check's `"run"` against
the options, so that `jpm mc-publish --check-config` works too and the help and the manifest stay alike.
