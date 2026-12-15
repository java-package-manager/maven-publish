# Contributing to maven-publish

maven-publish is the `jpm maven-publish` extension, also on the `publish` alias. [AGENTS.md](AGENTS.md) has the same facts for AI agents; the
plan for jpm and its extensions is jpm's [ROADMAP.md](https://github.com/java-package-manager/jpm/blob/main/ROADMAP.md).

## Build, test, run

It needs jpm and a JDK 21.

```sh
jpm check     # the checks (jpm-format's formatting and lint among them), then the tests, as CI runs them
jpm format    # format the sources with jpm-format
jpm build
JPM_EXE=jpm JPM_PROJECT_DIR=/path/to/a/project jpm start -- --dry-run   # after `jpm build` in that project
```

## Rules for the code

- No dependencies besides jpm's client (`dev.jpm:jpm-api` (from `https://repo.thenextlvl.net`)).
- No `//` or `/* */` comments ([docs/adr/0001](docs/adr/0001-decisions-live-in-adrs.md)). Decisions go
  into [docs/adr](docs/adr); Javadoc is fine.
- maven-publish reads projects through jpm's protocol, with the client from `dev.jpm:jpm-api` (from `https://repo.thenextlvl.net`), never
  by parsing `project.jsonc` or sources itself.
- No stability before 1.0: options and settings may change in any release, with no deprecation period.

## Workflow and releases

- One local branch per change; the tests pass before it is merged into `main`; `main` is pushed once.
- Each change that users notice comes with a changeset (`jpm changeset`); `jpm check` fails without one.
- Once merged into `main`, CI keeps a *Version* pull request with the new version and `CHANGELOG.md`. Merging
  it tags the commit (jpm builds extensions from source, so the tag is the release) and creates a GitHub
  release with `maven-publish.schema.json`, for its stable URL.
