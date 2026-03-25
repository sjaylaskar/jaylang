# Security Policy

## Supported versions

The most recent tagged release is the only version assumed to receive security fixes.

| Version | Supported |
| --- | --- |
| latest | Yes |
| older releases | No |

## Reporting a vulnerability

Before making the repository public, enable GitHub's private vulnerability reporting for this repository.

Until a dedicated security contact is published, please do **not** disclose a suspected vulnerability in a public issue. Use a private channel controlled by the repository owner or GitHub Security Advisories.

When reporting, include:

- affected JayLang version
- JDK version and operating system
- minimal reproduction input
- impact assessment
- any workaround you have identified

## Security scope notes

JayLang compiles and runs user-supplied source code. Treat compiled programs as ordinary JVM applications and apply the same operating-system, JVM, module-path, and network hardening you would apply to Java workloads.
