# Contributing to JayLang

Thanks for considering a contribution.

## Before you start

- Read `README.md`, `SECURITY.md`, and `CODE_OF_CONDUCT.md`.
- Open an issue before large feature work so design direction can be aligned early.
- Keep changes small, reviewable, and test-backed.

## Development requirements

- JDK 21 or newer
- POSIX shell for local `build.sh`, `dist.sh`, and `smoke_test.sh`
- Python 3 only if you need to regenerate `lib/asm.jar` from `tools/repackage_jdk_asm.py`

## Build and test

```bash
./build.sh
./smoke_test.sh
```

For a release-style packaging pass:

```bash
./dist.sh
```

## Coding expectations

- Preserve the existing Java-style copyright header in `.java`, `.jl`, `.sh`, and launcher files.
- Prefer native direct-backend support over adding new compatibility fallbacks.
- Add or update examples when introducing user-facing features.
- Extend `smoke_test.sh` for every bug fix that changes observable compiler/runtime behavior.
- Keep public CLI behavior documented in `README.md`.

## Pull requests

Please include:

- a clear problem statement
- a concise summary of the implementation
- test coverage or rationale when tests are not practical
- any user-visible behavior changes in `CHANGELOG.md`

By submitting a contribution, you agree that it may be distributed under the repository license.
