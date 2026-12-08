# Contributing to KMP Resources

Thanks for your interest! This repository contains the **KMP Resources IDE plugin** (IntelliJ IDEA / Android Studio)
and — from 2.0 on — the **KMP Resources Gradle plugin** plus a shared `core` library.

## Branches

| Branch      | Purpose                                                                   |
|-------------|---------------------------------------------------------------------------|
| `feature/*`, `fix/*`, `chore/*` | Your work. Branch off `staging`.                        |
| `staging`   | Integration branch. Every PR targets `staging`. Pre-releases (`-beta.N`) are published from here. |
| `main`      | Released code only. Updated by the maintainer via PR from `staging`; releases are published automatically. |

**Never open a PR against `main`.**

## Commits & PR titles

We use [Conventional Commits](https://www.conventionalcommits.org/): `feat(ide): …`, `fix(gradle): …`, `chore(ci): …`.
Scopes: `core`, `gradle`, `ide`, `ci`, `docs`, `deps`. The PR title is checked automatically and becomes the squash commit.

## Local setup

- JDK 21
- `./gradlew check` – unit + platform tests, coverage
- `./gradlew runIde` – start a sandbox IDE with the plugin (run config *Run Plugin*)
- `./gradlew verifyPlugin` – JetBrains Plugin Verifier

## IDE plugin rules (non-negotiable)

- No blocking work on the EDT. Use `readAction {}` / `smartReadAction {}` and `writeCommandAction {}` from coroutines.
- Never swallow `ProcessCanceledException` / `CancellationException`.
- Prefer indexes and `CachedValue`s with narrow modification trackers over project-wide PSI scans.
- Services get their `CoroutineScope` injected via the constructor.

## Supporting a new IDE version

When a new IntelliJ IDEA release (or a bug-fix update of the newest one) comes out:

1. Add it to `pluginVerifierIdes` in `gradle.properties` and, if it is the newest, put it into the CI job
   *IDE tests (IntelliJ 2026.3)* (`.github/workflows/ci.yml`, `-PplatformVersion=…`); update `docs/compatibility.md`.
2. Run the IDE plugin tests against exactly that version:
   `./gradlew :ide-plugin:test -PplatformVersion=<version>`. `SynchronousDocumentSaveTest` must pass there: saving
   relies on internals of the asynchronous document saving since 2026.3 (the 1,000,000-character compare limit of
   `FileDocumentManagerImpl.isSaveNeeded`, `fsync(VirtualFile)` of the file system, the `AsyncFileContentWriteRequestor`
   interface), which can change in any update. Its test `testTheInternalsOfAsynchronousSavingAreStillThere` fails
   when the interface or `fsync` is gone; then adapt `SynchronousDocumentSave` before releasing.
3. `./gradlew verifyPlugin`.

## Reporting issues

Use the issue forms. Crash reports created from the IDE's error dialog are labelled automatically.
