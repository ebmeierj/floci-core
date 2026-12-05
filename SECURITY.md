# Security Policy

## Supported Versions

Only the latest floci-core release receives security fixes; a fix ships as a patch release on its own schedule,
independent of the emulators' releases. Each emulator pins an exact floci-core version, so a fix reaches users when
that emulator releases with the new version (see [Releases](https://github.com/floci-io/floci-core/releases)).

## Reporting a Vulnerability

Please do **not** open public GitHub issues for security vulnerabilities.

Report them privately via
[GitHub private vulnerability reporting](https://github.com/floci-io/floci-core/security/advisories/new).
This is the only supported reporting channel and produces a private
thread with the maintainers.

If you found the problem through one of the emulators and are not sure whether it lives in floci-core, report it in
that emulator's repository; the maintainers move it here if it does.

Expect an initial acknowledgement within a few business days. Once the
report is confirmed, we will coordinate a fix, a release, and (where
appropriate) a security advisory with CVE assignment.
