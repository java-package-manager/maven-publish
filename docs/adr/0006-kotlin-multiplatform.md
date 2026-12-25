# 0006. Kotlin Multiplatform libraries

Status: accepted

## Context

jpm compiles a Kotlin module for several targets. What consumers need to use such a library from their own shared code
is defined by what the Kotlin Gradle plugin publishes, and Gradle, jpm and Kotlin's IDE support read nothing else.

## Decision

- The layout is the Kotlin Gradle plugin's: a component for each target, and the module's own coordinates, whose
  `.module` file refers to them with `available-at` (`KotlinPublication`). Variant names, attributes and
  `kotlin-project-structure-metadata.json` (format 0.3.3) were compared with those of kotlinx-serialization-core 1.9.0.
- jpm compiles; maven-publish packages. The klibs and the declarations of shared code come from jpm's `project/kotlin`
  (jpm's ADR 0033), so maven-publish knows nothing of Kotlin's compilers.
- The components of the targets are uploaded before the module's own, which names them, so that an upload that fails in
  between leaves nothing that refers to a missing file.
- The POM of the module has packaging `pom` and depends on the JVM component: its jar has no classes, and a Maven
  project that depended on it as a jar would compile against nothing.
- Dependencies are written with the coordinates of their root module (`kotlinx-coroutines-core`, not
  `kotlinx-coroutines-core-js`) also in a target's POM and `.module`: consumers pick the variant themselves.
- A target that has no Kotlin sources is an error. Leaving it out would publish a library that says nothing about why
  one of its targets is missing.
- The names of the targets' components count when modules are checked for equal coordinates (ADR 0002): a module `lib-js`
  next to a multiplatform `lib` is refused.
- Every version is published completely, with all targets, by one run. Publishing some targets from Linux and others
  from a Mac would need merging `.module` files that are already immutable in the repository.
