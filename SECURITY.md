# Security policy

X Omnicron moves files, messages, the clipboard and the screen between your own devices, so
security problems matter. Thank you for reporting them responsibly.

## Supported versions

Security fixes go into the latest release. Please check that a problem still exists in the
[latest release](https://github.com/dev-shinigami-2026/X-Omnicron/releases/latest) before
reporting it.

## Reporting a vulnerability

Please **don't** open a public issue. Report it privately instead:

1. Open the repository's **Security** tab.
2. Choose **Report a vulnerability**
   ([direct link](https://github.com/dev-shinigami-2026/X-Omnicron/security/advisories/new)).
3. Describe the problem, the affected version and system, and the steps to reproduce it.

Only the maintainer can see the report. You'll get an answer there, and the fix will be published
in a new release, with credit to you if you like.

## In scope

- Pairing, the pairing code and the connection password
- The encrypted connection (TLS) and the keys pinned at pairing
- Encrypted storage on the device
- Per-device permissions and the Security Center
- The web viewer (its local certificate authority, HTTPS server and browser pairing)
- The published packages and the build workflow that makes them

## Known limits

[RELEASE-NOTES.md](X-Omnicron-Distribution/Documentation/RELEASE-NOTES.md#known-limits) lists the
limits that are already known. No software can promise to be completely secure.
