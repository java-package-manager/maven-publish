# maven-publish

## 0.10.0

### Minor Changes

- Kotlin Multiplatform modules are published the way the Kotlin Gradle plugin does it: a component for each target (`my-lib-jvm`, `my-lib-js`, `my-lib-linuxx64`) and the module itself, whose metadata lets other projects use the library from their shared code. Needs jpm 0.37.0 or newer.
  
  Sources jars, javadoc jars and Maven Central bundles are written by jpm's jar writer, so their bytes no longer depend on the JDK's zlib.

## 0.9.2

### Patch Changes

- Releases come from changesets and are GitHub releases with `maven-publish.schema.json` attached, so the schema has a stable URL: `https://github.com/java-package-manager/maven-publish/releases/latest/download/maven-publish.schema.json`.

## 0.9.1

### Patch Changes

- A module named with `--module` is passed over in silence when it has no `maven-publish.jsonc` of its own in a workspace whose root has none, as it already was without `--module`. jpm-changeset publishes every module with `--module`, so such a module (a plugin for mc-publish, say) failed the release with "No repository to publish to".
