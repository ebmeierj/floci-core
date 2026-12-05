# Contributing to floci-core

floci-core is the infrastructure the Floci emulators share ([floci](https://github.com/floci-io/floci),
[floci-az](https://github.com/floci-io/floci-az), [floci-gcp](https://github.com/floci-io/floci-gcp),
[floci-oci](https://github.com/floci-io/floci-oci)), built as one Quarkus extension. A change here reaches every
emulator, so it is held to their strictest rules.

## Getting started

- Java 25 and Docker.
- `./mvnw verify` builds every module and runs the unit and integration tests.
- `./mvnw checkstyle:check` runs the style rules (the same rules the emulators use, from `build-tools`).

## Ground rules

- **Shared code only.** Code moves here when more than one emulator uses it. Code that only one emulator needs stays
  in that emulator, however generic it looks.
- **Mechanics, not cloud semantics.** Wire formats, API shapes, error codes, token claims and ciphertext layouts stay
  in each emulator, so each keeps matching its real cloud.
- **No silent breaks.** Data an emulator wrote with its last release must load unchanged, and every user-facing
  config key keeps working (an old key is accepted with a deprecation warning). A change to an on-disk format is a
  major version.
- **No behavior change in a move.** A pull request that moves a class here from an emulator keeps its behavior; fixes
  and features go in their own pull requests.
- Tests come with the change. Storage changes come with golden files that pin the bytes on disk.

## Code style

- Conventional Commits for commit messages and pull request titles (`feat:`, `fix:`, `refactor:`, `test:`,
  `docs:`, `chore:`).
- Every commit carries a DCO sign-off (`git commit -s`).
- No `var`; write the explicit type. Import a type rather than qualifying it. Imports: other packages, then `javax`,
  then `java`, then static imports (enforced by Checkstyle).

## Pull requests

- One logical change per pull request.
- Describe what changes for the emulators, and which emulator versions you tested it with.

## Reporting security issues

Do not open public issues for vulnerabilities; see [SECURITY.md](SECURITY.md).
