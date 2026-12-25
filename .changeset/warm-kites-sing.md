---
"maven-publish": minor
---

Kotlin Multiplatform modules are published the way the Kotlin Gradle plugin does it: a component for each target (`my-lib-jvm`, `my-lib-js`, `my-lib-linuxx64`) and the module itself, whose metadata lets other projects use the library from their shared code. Needs jpm 0.37.0 or newer.

Sources jars, javadoc jars and Maven Central bundles are written by jpm's jar writer, so their bytes no longer depend on the JDK's zlib.
