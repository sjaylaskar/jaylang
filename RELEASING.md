# Releasing JayLang

This document describes the minimum steps for cutting a public GitHub release.

## Pre-release checklist

1. Update version strings in:
   - `src/main/java/jaylang/cli/Main.java`
   - `README.md`
   - `dist.sh`
   - `CHANGELOG.md`
2. Run:

   ```bash
   ./build.sh
   ./smoke_test.sh
   ./dist.sh
   ```
3. Verify the distribution archive contains:
   - `LICENSE`
   - `NOTICE`
   - `THIRD_PARTY_NOTICES.md`
   - built jars under `lib/`
   - examples, sources, and launchers
4. Confirm GitHub Actions CI is green.
5. Tag the release as `vX.Y.Z`.

## Release artifacts

The GitHub release workflow is expected to publish:

- source archive (`.zip` / `.tar.gz` from the Git tag)
- binary distribution archive from `dist.sh`
- optional checksums file (`SHA256SUMS`)

## Post-release

- publish release notes derived from `CHANGELOG.md`
- update any compatibility/support matrix if JDK support changed
- mark superseded versions unsupported in `SECURITY.md` if needed
