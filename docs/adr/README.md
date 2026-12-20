# Architecture decision records

Why mc-publish's code is the way it is, where that is not obvious from the code. The sources have no
comments (see [0001](0001-decisions-live-in-adrs.md)).

| ADR                                                  | Decision                                                            |
| ---------------------------------------------------- | ------------------------------------------------------------------- |
| [0001](0001-decisions-live-in-adrs.md)               | Decisions live in ADRs, not in code comments                        |
| [0002](0002-one-object-per-store.md)                 | One object for each store, named by its key                         |
| [0003](0003-stores-fail-alone.md)                    | A failing store does not stop the others                            |
| [0004](0004-jpm-builds-first.md)                     | jpm builds before mc-publish runs; mc-publish does not build        |
| [0005](0005-one-validation-for-check-and-publish.md) | `jpm check` and publishing read mc-publish.jsonc with the same code |
