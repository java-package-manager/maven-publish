# 0002. What the POM and the Gradle module metadata say

Status: accepted

## Decision

- `dev` and `test` dependencies are not for consumers and are left out of the POM, except dev
  dependencies with `"api": true`, which consumers compile against (`Pom`).
- The POM lists dependencies first: they explain everything that would make it unusable.
- A Gradle module metadata file (`.module`) is published next to the POM for what a POM cannot say,
  such as `"api"` dev dependencies (`Main`). The POM carries the marker Gradle looks for before it reads
  the `.module` file.
- In the `.module` file, `org.gradle.jvm.version` is a number, as in Gradle's own files, and a classified
  jar is referred to the way Gradle refers to it (`thirdPartyCompatibility.artifactSelector`)
  (`GradleModule`).
- Settings live in `maven-publish.jsonc`, not in `project.jsonc`: jpm's manifest declares extensions but
  holds none of their settings. A module's file overrides the workspace root's, key by key (`Project`).
- `"name"` and `"group"` in `maven-publish.jsonc` replace the module's name and group in everything published,
  including what sibling modules' dependencies refer to, so a module can keep its name in the workspace and its
  old Maven coordinates (`Project.Module`). Modules do not inherit the root's `"name"`, since they would
  all be published under it. Modules that would be published with the same
  group and artifact id are refused, even when their versions differ or `--module` publishes only one of them,
  since jpm-changeset publishes modules one at a time (`Main`).
- maven-publish shares jpm's `publish` alias with other extensions (jpm's ADR 0023), and jpm-changeset runs
  `jpm publish --module <name>` for every module it releases. A module without a group, with `"skip": true`,
  or that ADR 0004 leaves out for having no settings of its own, is therefore passed over in silence, also when
  named with `--module`, and a call with nothing to publish exits 0 without output: the module may be another
  extension's. A module name that does not exist is still an error (`Main.select`).
- jpm builds the project before running maven-publish (`"requires": ["build"]`), so maven-publish no longer runs
  `jpm build` itself and has no `--no-build`; it publishes the jars that build left in `dist/`.
