# Security policy

## Reporting a vulnerability

Please report vulnerabilities privately through GitHub:
**Security → Report a vulnerability** on https://github.com/Jakolcz/midpoint-mcp/security.
Don't open a public issue.

Include what you found, how to reproduce it, and which version or commit you tested. You'll get an answer as soon as
possible; this is a small project, so please allow a few days.

## What counts

This server connects AI assistants to the system that controls a company's access rights. Especially relevant:

- any way a tool changes data in midPoint or a target system;
- passwords, encrypted values, security answers, connector secrets or tokens appearing in tool output or logs;
- a user seeing data their own midPoint authorizations don't allow, or a fallback to a privileged account;
- query injection through tool arguments;
- midPoint content that can steer the assistant because it isn't returned as marked data;
- TLS verification that can be switched off.

## Supported versions

Security fixes go into a new release; only the latest release is supported. The
[README](README.md#verify-a-release) shows how to check that a download is genuine.
