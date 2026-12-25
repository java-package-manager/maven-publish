# maven-publish

`jpm maven-publish` for [jpm](https://github.com/java-package-manager/jpm): publishes your modules to any Maven
repository (Reposilite, Nexus, Artifactory, GitHub Packages, a folder), to your local `~/.m2`, or to **Maven Central**
through the Sonatype Central Portal. It was called jpm-publish (`jpm publish`) before 0.7.0.

It is a jpm extension, declared in the `"extension"` block of its `project.jsonc`: the command `maven-publish`, also
on the `publish` alias, which other extensions such as [mc-publish](https://github.com/java-package-manager/mc-publish)
share, so `jpm publish` runs every one of them. It needs a jpm that reads that block (0.23.0 or newer), and reads the
project through jpm's protocol (`jpm api`); its one dependency is jpm's client, `dev.jpm:jpm-api` (from
`https://repo.thenextlvl.net`).

```sh
jpm add maven-publish           # in the project; github:java-package-manager/maven-publish
jpm maven-publish --help
```

## What it publishes

For each module with a `"group"` (in a workspace, every such module unless it sets `"skip": true`):

- the jar from `jpm build`, which jpm runs first (the command `"requires"` it);
- a POM generated from `project.jsonc`. Runtime dependencies are listed with the versions jpm resolved,
  with their exclusions and classifiers; `"runtimeOnly": true` becomes Maven's runtime scope. `dev`
  dependencies with `"api": true` (Gradle's `compileOnlyApi`) become provided; other `dev` and `test`
  dependencies are left out, since consumers never need them. Workspace siblings are referred to by
  their coordinates. Git dependencies are refused, because Maven users cannot resolve them;
- Gradle Module Metadata (`.module`), which says what a POM cannot: `"api": true` dev dependencies are
  compiled against but not run with. Gradle and jpm read it (consumers get them on the compile classpath
  only); Maven reads the POM, where provided is not passed on;
- a sources jar, and a javadoc jar (always for Maven Central, otherwise with `--javadoc` or
  `"javadoc": true`), built with the module's own JDK and release. Both cover every folder in the
  module's `"sources"` (and the sources jar every `"resources"` folder), not only the first;
- for a Kotlin Multiplatform module, a component for each target as well (see below);
- `.md5`, `.sha1`, `.sha256` and `.sha512` checksums, and the artifact's `maven-metadata.xml`, updated
  rather than replaced;
- `.asc` signatures from gpg, when signing is on (always for Maven Central).

What it publishes is reproducible: the same sources, `project.lock` and JDK give the same files and
checksums on any machine, in any time zone and language (jpm's jar writer, which does not depend on the JDK's zlib,
writes every jar; javadoc is written in English). Only `maven-metadata.xml` changes, since it records when a version was published.

Release versions are never overwritten. `-SNAPSHOT` versions go to the repository's `"snapshots"` URL
when one is set.

Modules without a `"group"`, with `"skip": true`, or without a `maven-publish.jsonc` of their own in a workspace
whose root has none, are passed over in silence, also when named with `--module`: on the `publish` alias they may
be another extension's (a Minecraft plugin for mc-publish). When there is nothing to publish, `jpm maven-publish` exits 0 without output; when no extension on `jpm publish` has
anything to do, jpm exits 3 (nothing to do), which `jpm changeset publish` takes as "do not tag this module".
maven-publish never exits 3 itself.

### Kotlin Multiplatform

A module whose `"kotlin"` in `project.jsonc` has other targets than the JVM is published the way the Kotlin Gradle
plugin does it, so projects built with jpm or Gradle can depend on it from their shared code (this needs jpm 0.37.0 or
newer):

- each target under its own name, such as `my-lib-jvm`, `my-lib-js`, `my-lib-wasm-js` and `my-lib-linuxx64`, with its
  jar or klib, sources, POM and `.module` file;
- `my-lib` itself, the one to depend on: its `.module` file names the targets' components, and its jar has the compiled
  declarations of the code they share (`src`, and `src-native` and `src-wasm` when several native or Wasm targets are
  built).

Maven reads no `.module` files. A Maven project depends on `my-lib-jvm`, or on `my-lib` with `<type>pom</type>`, which
brings it. All targets are published at once: Apple's can only be built on a Mac, so a library that has some is
published from one. Every target needs Kotlin sources, and the javadoc jars, which Maven Central requires, are empty
for all but the JVM.

## Configuration

The POM's metadata comes from `project.jsonc`:

```jsonc
{
  "name": "my-lib",
  "group": "com.example",
  "version": "1.0.0",
  "description": "What it does",
  "license": "Apache-2.0",                    // an SPDX id
  "url": "https://github.com/me/my-lib"
}
```

Everything else lives in `maven-publish.jsonc` next to it. On the workspace root it applies to every module;
a module's own `maven-publish.jsonc` overrides it key by key (`"javadoc"` is merged, see below). The root needs none: when it has no
`maven-publish.jsonc` but some modules have their own, only those modules are published, and the repositories
come from their files.

For completion and checks in IDEs, add the schema. With jpm 0.26.0 or newer, the
[jpm plugin](https://github.com/java-package-manager/jpm-intellij) finds it without the line, since maven-publish
declares it as the schema of `maven-publish.jsonc`:

```jsonc
"$schema": "https://github.com/java-package-manager/maven-publish/releases/latest/download/maven-publish.schema.json"
```

```jsonc
{
  "repositories": {
    "faststats": {
      "url": "https://repo.faststats.dev/releases",
      "snapshots": "https://repo.faststats.dev/snapshots"
    },
    "central": { "type": "central" }         // "publishingType": "automatic" (default) or "user_managed"
  },
  "developers": [ { "id": "me", "name": "My Name", "email": "me@example.com" } ],
  "scm": "https://github.com/me/my-lib",     // defaults to "url" on GitHub, GitLab and Codeberg
  "javadoc": true,                            // also for repositories other than Central
  "sign": false,                              // defaults to true for Central only
  "skip": false,                              // true leaves this module out
  "name": "my-lib",                           // the published artifact id, instead of the module's name
  "group": "com.example"                      // the published group id, instead of the module's group
}
```

`"name"` and `"group"` change only what is published: the module keeps its own name and group in the
workspace (`workspace:api`, `--module api`), and published modules that depend on it refer to the published
coordinates. A `"group"` in the root's file applies to every module; a workspace root's `"name"` does not.
Two modules that would be published with the same group and name are an error, also with `--module`.

`"javadoc"` can also be an object, which turns javadoc on and adds custom tags:

```jsonc
"javadoc": {
  "tags": {
    "apiNote": "a:API Note:",
    "implSpec": "a:Implementation Requirements:"
  }
}
```

Each value is `placement:title`, as javadoc's `-tag` option takes it after the name (`a` allows the tag
everywhere). Modules inherit the root's `"javadoc"`: `true` or an object in a module keeps the root's tags, and the
module's own are added (they win over the root's of the same name). `"javadoc": false` turns it off.

`jpm check` validates `maven-publish.jsonc` and what publishing needs, without building, signing or uploading
and without credentials, as the check `maven-publish:config`: unknown keys and wrong values in every
`maven-publish.jsonc`, at their lines (publishing refuses them too); for the modules that would be published,
repositories that cannot be told apart, dependencies Maven users cannot resolve, and, when a repository has
`"type": "central"`, what Maven Central requires (see below). What would make publishing fail is an error; what the
Central Portal would reject, such as `"sources": false`, a warning. With nothing to publish it passes in silence.

`jpm maven-publish` with one repository configured publishes there; with several, name one
(`jpm maven-publish faststats`, or `--repository faststats`, which the `publish` alias takes as well:
`jpm publish --repository faststats`). `jpm maven-publish https://repo.example.com/releases` publishes to a URL
directly, and `jpm maven-publish --local` to `~/.m2/repository`.

## Credentials

Credentials never go in `project.jsonc` or `maven-publish.jsonc`. They come from the environment:

| Variable | |
|---|---|
| `MAVEN_PUBLISH_<REPOSITORY>_USERNAME`, `_PASSWORD` | For one repository, e.g. `MAVEN_PUBLISH_FASTSTATS_USERNAME` (the name upper-cased, other characters as `_`) |
| `MAVEN_PUBLISH_USERNAME`, `MAVEN_PUBLISH_PASSWORD` | For any repository |
| `MAVEN_PUBLISH_CENTRAL_USERNAME`, `_PASSWORD` | The user token from the Central Portal (Account, Generate User Token) |
| `JPM_SIGNING_KEY`, `JPM_SIGNING_PASSWORD` | The gpg key to sign with, and its passphrase |
| `JPM_SIGNING_KEY_FILE` | An ASCII-armored private key to import into a throwaway keyring (for CI) |

## Maven Central

Maven Central requires a description, url, license, developers, scm, sources, javadoc and signatures, and
release versions. `jpm maven-publish central` checks all of them before building anything and says what is
missing, and `jpm check` does too when a repository has `"type": "central"`. It uploads every module as one deployment, then waits for the Portal to validate and publish it
(`--no-wait` returns right after the upload).

## Options

```
[repository]           a name from "repositories", or a URL (jpm maven-publish only)
--repository <name>    the same, as an option (also on the publish alias)
--local                publish to ~/.m2/repository
--module <name>        publish only this module (repeatable)
--dry-run              build everything into .cache/maven-publish/ and list what would be uploaded
--no-sources, --no-javadoc, --javadoc
--sign, --no-sign
--no-wait              Maven Central: do not wait for validation
```

jpm checks every call against these (they are declared in `project.jsonc`) and builds the project before
running maven-publish, so there is no `--no-build` any more.

## Developing

```sh
jpm check     # the checks (jpm-format's formatting and lint among them), then the tests, as CI runs them
jpm format    # format the sources with jpm-format
jpm build
JPM_EXE=jpm JPM_PROJECT_DIR=/path/to/a/project jpm start -- --dry-run   # after `jpm build` in that project
```

## Releasing

Releases come from changesets: `jpm changeset` adds one to a pull request, and once merged, CI keeps a
*Version* pull request with the new version and `CHANGELOG.md`. Merging it tags the commit with the version (plain,
no `v` prefix) and creates a GitHub release with `maven-publish.schema.json`, for its stable URL. jpm builds
extensions from their source, so the tag is the release: `jpm add maven-publish`
installs the newest tag, and `jpm update` moves to newer ones
(`jpm update --latest` past the declared range, e.g. from 0.x to 1.0).

## License

MIT, see [LICENSE](LICENSE).
