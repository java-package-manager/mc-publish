---
"jpm-mc-publish": minor
---

Hangar: without `"channel"`, the channel is looked up in the project's channels: releases go to Release (or the first channel that is not unstable), pre-releases to a channel flagged Unstable, preferably one named like the pre-release; a project without one fails the store instead of publishing a pre-release as stable
