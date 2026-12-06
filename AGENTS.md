# CockPit

A desk display on a spare Android tablet: a Rust **Host** on the PC pushes **Snapshots** over `adb reverse` to a Kotlin app that renders them (ADR 0001). Read `GLOSSARY.md` and `docs/adr/` before working here.

## Public repo

- Paths in code, tests, docs and commits use `$HOME`, `~` or a temp dir. Real home directories, usernames, hostnames and the tablet's serial stay out of the repo: the serial lives only in the Host's config under `~/.config` and in devlab's machine config.

## Agent skills

### Issue tracker

GitHub issues on `CPT-Dawn/CockPit` through `gh`, with sub-issues and native blocked-by edges. See `docs/agents/issue-tracker.md`.

### Triage labels

The five canonical names, unchanged. See `docs/agents/triage-labels.md`.

### Domain docs

Single context: `GLOSSARY.md` and `docs/adr/` at the root. See `docs/agents/domain.md`.
