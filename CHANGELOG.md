# maven-publish

## 0.9.1

### Patch Changes

- A module named with `--module` is passed over in silence when it has no `maven-publish.jsonc` of its own in a workspace whose root has none, as it already was without `--module`. jpm-changeset publishes every module with `--module`, so such a module (a plugin for mc-publish, say) failed the release with "No repository to publish to".
