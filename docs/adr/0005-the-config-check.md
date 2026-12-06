# 0005. The config check

Status: accepted

## Decision

- maven-publish adds one check to `jpm check`, `maven-publish:config` (`--check-config`, jpm's ADR 0023). It covers
  the settings and the POMs: both are what a release would trip over, and one check loads the project once.
- `Settings` is the only code that knows the keys and values of `maven-publish.jsonc`. Publishing refuses what it
  reports as errors (`Project.from`, `Project.settings`), and the check reports the same problems with their lines,
  so the two never disagree. Keys a file does not know are errors, as the schema says.
- The check selects modules as publishing does (`Main.select`) and resolves repositories with the same code
  (`Main.repositories`, `Main.repository`). It never builds, signs, uploads or reads credentials: missing
  credentials and keys are not problems, since CI has them and a laptop need not.
- Maven Central's requirements are checked only when Central is among the repositories (a repository with
  `"type": "central"`, or `--repository central`); a project that publishes elsewhere has no use for them. What
  publishing to Central refuses (`Pom.centralProblems`, `"sign": false`) is an error; what the Central Portal rejects
  after the upload (no sources or javadoc jar) is a warning.
- Errors in the settings files stop the check before the modules are looked at: modules cannot be selected from
  settings that do not load.
