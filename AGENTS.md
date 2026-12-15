# AGENTS.md

Facts for AI agents working on maven-publish (`jpm maven-publish`, also on the `publish` alias). Reasons are in [CONTRIBUTING.md](CONTRIBUTING.md) and
[docs/adr](docs/adr).

## Commands

| What | Command |
|---|---|
| Checks (jpm-format's formatting and lint, changesets), then the tests, as CI runs them | `jpm check` |
| Tests | `jpm test` |
| Format | `jpm format` |
| Build | `jpm build` |
| Changeset for a change | `jpm changeset` |
| Dry run on a project (after `jpm build` there: jpm builds before the command, `jpm start` does not) | `JPM_EXE=jpm JPM_PROJECT_DIR=<project> jpm start -- --dry-run` |

## Where things live

- `project.jsonc`'s `"extension"`: the command, its options and the `publish` alias (jpm's ADR 0023).
- `src/dev/jpm/mavenpublish/Main.java`: the command. `Project.java`: the project, read with jpm's client (`JpmClient`, `jpm api`).
- `Pom.java`, `GradleModule.java`: what is published. `Artifacts.java`: jars, javadoc, signing.
- `Settings.java`: the keys and values of maven-publish.jsonc, validated in one place. `Check.java`: `jpm check`'s
  `maven-publish:config` (`--check-config`).
- `Repository.java`: Maven repositories and Maven Central. `test/dev/jpm/mavenpublish/MavenPublishTest.java`: tests.
- `maven-publish.schema.json`: the schema of maven-publish.jsonc.

## Rules that must not be broken

- No dependencies besides jpm's client; no `//` or `/* */` comments (decisions go into `docs/adr`).
- Read projects through jpm only.
- A new option goes into the help and the `"extension"` block; the tests check both.
- A module it has nothing to do for (no `"group"`, or `"skip": true`) is passed over without output.
- Do not push, tag, or file issues without being asked.

## Done means

`jpm check` (which includes the comment lint) passes, the README describes user-facing changes, a changeset describes
them, and the commit message says what changed and why.
