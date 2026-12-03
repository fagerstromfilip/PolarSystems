# Contributing

- Open pull requests against `rawhide`.
- CI must be green: `./gradlew build` (compiles and tests every module) and, in `crates/polarscript-tests`, `cargo test` (PolarScript's Lua suite).
- New dependencies must use an AGPL-compatible OSI license.
- No secrets in the repository.
- All user-facing bot text goes through `kt/polar-i18n` (English).
- Every release adds a `CHANGELOG.md` entry; every new command needs `/help` text (a test enforces it).
- By contributing you agree your work is licensed under AGPL-3.0-or-later.
