# 0004. jpm builds before mc-publish runs

Status: accepted

mc-publish ran `jpm build` itself (`jpm build --bundle` when a module packages a bundle, or with `--bundle`),
unless `--no-build` was given. Since jpm's ADR 0023, an extension declares what it runs in the `"extension"` block
of its `project.jsonc`, with `"requires"`: built-in commands that jpm runs once before the call. Several extensions
answer `jpm publish` (maven-publish for libraries, mc-publish for plugins), and each building the workspace again
would build it once per extension, with options that need not agree.

So `jpm mc-publish` requires `build --bundle`, and mc-publish no longer builds: jpm builds every module once, before
any store runs, and a failing build stops the call before mc-publish starts. `--bundle` builds every module's jar and
also its bundle jar, so both are there, and mc-publish uploads the bundle jar of the modules with
`"package": "bundle"` and the plain jar of the others, as it did. `--no-build` and `--bundle` are gone: the build is jpm's, and which
jar a module publishes is its `"package"`; `--file` still uploads any other file.

`--dry-run` and `--sync-only` used to skip the build. They no longer do, since `"requires"` holds for every call; a
dry run that builds checks a little more, and `JPM_EXE=jpm jpm start -- --dry-run` still runs without a build while
developing mc-publish.

`jpm publish --module <name>` runs every extension on the alias for that module, so a module without an
`mc-publish.jsonc` is not an error but nothing to do: mc-publish exits 0 without output, and jpm says so when no
extension did anything. Without `--module`, a project with no `mc-publish.jsonc` at all is still an error, which
tells a user who meant to publish a plugin how to configure it.
