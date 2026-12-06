# 0003. A failing store does not stop the others

Status: accepted

Publishing to several stores is not a transaction: there is no way to take a version back from Modrinth when
Hangar refuses it afterwards. Stopping at the first failure would only leave the later stores without the
release, and re-running would fail on the stores that already have it. So every store is tried, whatever
happened to the ones before it: a store whose object is invalid, whose token is missing or whose upload is
refused is reported, and the next one runs. The exit code is 1 when any store failed, after all were tried, and
`jpm mc-publish <store>` publishes to the failed one again.

What concerns every store stops the run before anything is uploaded: an `mc-publish.jsonc` that is not valid
JSONC and a store named on the command line that does not exist. A failing `jpm build` stops it before it starts,
since jpm runs the build first ([0004](0004-jpm-builds-first.md)).

Stores run one after the other, not in parallel, so the log reads in order and a rate limit is not hit by
several uploads at once.

`"optional": true` (Minotaur's `failSilently`) still runs the store and reports its failure, but leaves it out of the
exit code, for a store whose failure should not fail a release pipeline.

A store that syncs pages does it after its version is published, in the same run: when the pages fail, the store
fails with a message that says the version is published, so it is not published again by mistake.
`--sync-only` syncs the pages alone.
