---
name: publish-maven
description: Publish reown-kotlin SDK artifacts to Maven Central via Sonatype, and bump module versions. Use when releasing a new SDK version, bumping versions in Versions.kt, cutting the BOM_X.Y.Z release PR, running releaseAllSDKs or closeAndReleaseMultipleRepositories, recovering a failed release run, or setting up the required signing/portal credentials.
---

# Publishing to Maven Central

**Repository**: Maven Central via Sonatype OSSRH

## Version Management

Versions are centralized in `buildSrc/src/main/kotlin/Versions.kt` — all modules share the same version. Dependency versions live in the `gradle/libs.versions.toml` version catalog.

## Artifacts published

| Module | Group | Artifact ID |
|--------|-------|-------------|
| Foundation | com.reown | foundation |
| Core | com.reown | android-core |
| Sign | com.reown | sign |
| Notify | com.reown | notify |
| WalletKit | com.reown | walletkit |
| AppKit | com.reown | appkit |
| Modal Core | com.reown | modal-core |
| BOM | com.reown | android-bom |

## Publishing commands

CI runs these on every push to `master` (`.github/workflows/ci_release_artifacts.yml`); you normally don't run them yourself.

```bash
# Build and publish every SDK to Maven Local
./gradlew releaseAllSDKs -Ptype=local

# Publish to Sonatype staging (skips modules whose version is already on Maven Central)
./gradlew releaseAllSDKs -Ptype=sonatype

# Upload the open staging repositories to the Central Portal
./gradlew closeAndReleaseMultipleRepositories
```

## Required environment variables

- `CENTRAL_PORTAL_USERNAME` - Sonatype username
- `CENTRAL_PORTAL_PASSWORD` - Sonatype password
- `SIGNING_KEY_ID` - GPG key ID
- `SIGNING_KEY` - GPG private key (armored)
- `SIGNING_PASSWORD` - GPG key passphrase

## Publication includes

- Release AAR/JAR
- Sources JAR (`sourcesJar`)
- Javadoc JAR (`javadocJar` via Dokka)
- POM with license, developer, and SCM information

## Version Bumping Workflow

1. Update versions in `buildSrc/src/main/kotlin/Versions.kt`. Bump every module that changed since the last release, including `PAY_VERSION` and `POS_VERSION`: modules whose version is already on Maven Central are skipped, so an unbumped module ships nothing new.
2. Commit with message `chore: bump version to X.Y.Z` and merge it into `develop`.
3. Open a PR from `develop` to `master` named `BOM_X.Y.Z` and merge it with **"Create a merge commit"**, not squash. A squash leaves `master` out of `develop`'s history and the next release PR conflicts.
4. The push to `master` runs `ci_release_artifacts.yml`: it publishes the SDKs to Maven Central, then `ci_github_release.yml` creates the `BOM_X.Y.Z` tag and GitHub Release, dispatches the release sample builds (`ci_release_sample.yml`) and posts to Slack.
5. Don't create the tag or release by hand. If the artifacts were published but a later job failed, use "Re-run failed jobs" on that run, or run `ci_github_release.yml` with the version.
