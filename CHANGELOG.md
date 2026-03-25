# Changelog

All notable changes to JayLang are documented in this file.

The project broadly follows Semantic Versioning for release naming, while the compiler and runtime remain pre-1.0 software.

## [0.13.2] - 2026-03-24

### Added
- GitHub-ready repository metadata and governance files: `LICENSE`, `NOTICE`, `THIRD_PARTY_NOTICES.md`, `CONTRIBUTING.md`, `SECURITY.md`, `CODE_OF_CONDUCT.md`, `SUPPORT.md`, and `RELEASING.md`
- GitHub issue templates, pull request template, CI workflow, and tag-driven release workflow
- `SHA256SUMS` generation in the release workflow for binary artifacts
- Portable `.gitignore`, `.gitattributes`, and `.editorconfig`

### Changed
- Updated project versioning and release text to `JayLang 0.13.2`
- Improved `build.sh` manifest metadata for release artifacts
- Expanded `dist.sh` so release distributions include licensing and governance files
- Hardened the repository layout for a public source release: generated build outputs are no longer expected to be tracked in source control

### Notes
- This release is intended to make JayLang publicly releasable on GitHub with the expected project hygiene and release automation.
- It does not claim bug-free operation or long-term API stability.

## [0.13.1] - 2026-03-24

### Fixed
- Nested lambda emission bug affecting `SwingHello.jl`
- Self-contained demo behavior for socket, REST, SOAP, and JDBC examples
- Bundled classpath demo support and clearer diagnostics across several examples

### Added
- Networking, GUI, and database examples that run out of the box in the packaged distribution
