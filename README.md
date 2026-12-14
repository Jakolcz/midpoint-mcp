# midpoint-mcp

An [MCP](https://modelcontextprotocol.io) server that lets AI assistants such as Claude answer questions about your
[midPoint](https://evolveum.com/midpoint/), starting with "why did provisioning fail for this user?".
You run it yourself, next to your own midPoint. It only reads data.

This project is not affiliated with or endorsed by Evolveum. midPoint is a trademark of Evolveum.

## Status

Early development (milestone M3). The assistant can find users, show what access and accounts they have, list recent
provisioning errors and explain why provisioning failed for a user. It works in local mode (the assistant starts the
server, which uses your own midPoint credentials) and in remote mode (a company hosts it, and users log in through the
company's identity provider).

| Tool | What it does |
|---|---|
| `whoami` | The midPoint user the tools act as: OID, username, full name, e-mail. |
| `find_user` | Users whose username, full name or e-mail contains a text, ignoring case and accents; paged, sorted by username. |
| `get_user_access` | A user's roles, orgs, services and archetypes (direct or inherited, applied or not) and directly assigned resources; paged. |
| `list_user_accounts` | A user's accounts as midPoint stores them: resource, whether the account exists there, lifecycle state, operations waiting for a retry, latest status; paged. |
| `list_provisioning_errors` | Users with failed provisioning operations in the last 1 to 90 days, with each failed record (resource, time, status, midPoint's message); paged. |
| `explain_provisioning_failure` | For one user, per resource: the facts midPoint stored about the failure and a category set by fixed rules: `target_unreachable`, `credentials_rejected`, `account_already_exists`, `mapping_error`, or `unknown`. |
| `ping` | Checks that the server is running; does not contact midPoint. |

The categories come from an ordered rule table that needs both a structural fact and an error message fragment seen
on real midPoint versions ([ADR 0005](docs/adr/0005-failure-classification.md)). Anything else is `unknown`, with the
evidence attached: the server never guesses a cause. The fragments come from the LDAP connector so far, so failures on
other target systems are `unknown` until their messages are added.

In both modes every midPoint call acts as one person, with exactly that person's midPoint authorizations.

## Requirements

- JDK 25. Both `JAVA_HOME` and the `java` that starts the server must be JDK 25.
- Nothing else: the Maven wrapper downloads Maven.

## Build

```shell
./mvnw verify        # Windows PowerShell: .\mvnw.cmd verify
```

This checks formatting, runs the tests (the tools over MCP via HTTP and via stdio, against recorded midPoint responses)
and builds `server/target/quarkus-app/`. Run `./mvnw spotless:apply` to fix formatting.

Tests against a real midPoint need the [development midPoint](#development-midpoint) running and seeded, then:

```shell
./mvnw verify -Pmidpoint-it
```

## Run

### Local mode: Claude Code starts the server over stdio

The assistant starts the server as a child process and talks to it over stdin/stdout. No network port is opened.

1. Build as above.
2. Register the server with Claude Code, with your midPoint URL (including the context path) and your own midPoint
   credentials, the absolute path to the jar, and a JDK 25 `java` if the one on your `PATH` is older:

   ```shell
   claude mcp add --transport stdio --scope user --env MIDPOINT_URL=https://idm.example.com/midpoint --env MIDPOINT_USERNAME=jdoe --env MIDPOINT_PASSWORD=your-password midpoint-mcp -- java -jar /absolute/path/to/midpoint-mcp/server/target/quarkus-app/quarkus-run.jar
   ```

   `--scope user` stores the entry in your user configuration and makes it available in all your projects. Keep it
   that way: a project's `.mcp.json` is usually committed, and the password doesn't belong there. The same entry as
   JSON, for clients configured by file:

   ```json
   {
     "mcpServers": {
       "midpoint-mcp": {
         "command": "java",
         "args": ["-jar", "/absolute/path/to/midpoint-mcp/server/target/quarkus-app/quarkus-run.jar"],
         "env": {
           "MIDPOINT_URL": "https://idm.example.com/midpoint",
           "MIDPOINT_USERNAME": "jdoe",
           "MIDPOINT_PASSWORD": "your-password"
         }
       }
     }
   }
   ```

3. Start Claude Code, check with `/mcp` (or `claude mcp list`) that `midpoint-mcp` is connected, and ask it who you
   are in midPoint. It calls `whoami` and answers with your midPoint user.

### Remote mode: users log in through your identity provider

A company runs one server over Streamable HTTP. Each user logs in through the company's OIDC identity provider, and
each midPoint call acts as that user ([ADR 0006](docs/adr/0006-remote-login.md)):

1. The MCP client gets an access token for this server from the identity provider and sends it with every request.
   Without a valid one the server answers 401 and points to its metadata at
   `/.well-known/oauth-protected-resource/mcp`, which names the identity provider.
2. For each tool call the server exchanges that token at the identity provider (RFC 8693 token exchange) for one meant
   for midPoint, and calls midPoint with it. midPoint checks it and acts as the user it names. The user's own token
   never reaches midPoint, and there is no shared midPoint account.

```shell
export MCP_PUBLIC_URL=https://mcp.example.com/mcp
export OIDC_ISSUER_URL=https://sso.example.com/realms/example
export OIDC_CLIENT_ID=midpoint-mcp OIDC_CLIENT_SECRET=...
export MIDPOINT_URL=https://idm.example.com/midpoint
java -Dquarkus.profile=remote -jar server/target/quarkus-app/quarkus-run.jar
```

The server listens with plain HTTP on port 8080 on all interfaces: put it behind a reverse proxy that terminates TLS,
and set `MCP_PUBLIC_URL` to the URL clients use. It refuses to start when a setting is missing or unusable, or when
`MIDPOINT_USERNAME` or `MIDPOINT_PASSWORD` is set. All settings are under [Configuration](#configuration).

Behind the proxy (not tested yet): the metadata URL in a 401 is built from the request's `Host` header, not from
`MCP_PUBLIC_URL`, so let the proxy pass the public host on, or set `quarkus.http.proxy.proxy-address-forwarding=true`,
`quarkus.http.proxy.allow-x-forwarded=true`, `quarkus.http.proxy.enable-forwarded-host=true` and
`quarkus.http.proxy.trusted-proxies` to the proxy's address. The metadata path follows the path of `MCP_PUBLIC_URL`:
for `https://example.com/idm/mcp` it is `/.well-known/oauth-protected-resource/idm/mcp`, which the proxy must route to
the server unchanged.

What it needs:

- **Identity provider:** OIDC with RFC 8693 token exchange and JWT access tokens that carry a subject (`sub`). A
  confidential client for this server (`OIDC_CLIENT_ID`, `OIDC_CLIENT_SECRET`) that may exchange tokens. Users'
  tokens for this server must carry `MCP_PUBLIC_URL` in their audience (`aud`), plus whatever the provider needs to
  allow the exchange.
- **midPoint:** the `oidc` authentication module in the REST sequence, trusting the identity provider and naming the
  claim that holds the midPoint username; see
  [`060-security-policy.xml`](dev/midpoint/post-initial-objects/060-security-policy.xml). Give it the same `order` as
  `httpBasic`: midPoint picks a REST module by the `Authorization` scheme only among the modules of one order, and at
  another order every bearer request fails with HTTP 500. Each user needs a midPoint account with that username and
  the authorizations listed under [Configuration](#configuration).
- **MCP clients** that support MCP authorization (OAuth 2.1 with PKCE) and can register with the identity provider:
  as a pre-registered client, through Client ID Metadata Documents or through Dynamic Client Registration, whichever
  both support.

With Keycloak (tested with 26.8; the dev realm [`midpoint-realm.json`](dev/keycloak/midpoint-realm.json) has all of
this):

- Client `midpoint-mcp`: confidential, "Standard token exchange" on, and an Audience mapper for `midpoint`, which
  gives exchanged tokens their audience.
- Client `midpoint`: stands for midPoint as an audience; it logs nobody in.
- The MCP client gets two Audience mappers: "Included Client Audience" `midpoint-mcp` (Keycloak exchanges only tokens
  whose audience contains the exchanging client) and "Included Custom Audience" with `MCP_PUBLIC_URL`. For clients
  that register themselves, put both in a client scope they receive (not tested yet). Keycloak ignores the MCP
  `resource` parameter unless its experimental `resource-indicators` feature is on.

Know before you deploy:

- **midPoint trusts every token its identity provider signs.** Its `oidc` module checks the signature and expiry, not
  the audience, so a token any application got from the same issuer works against midPoint's REST API (seen on 4.8,
  4.10 and 4.11, see [docs/midpoint-notes.md](docs/midpoint-notes.md)). This server never passes tokens on, but keep
  it in mind when you choose the issuer midPoint trusts.
- Don't log `io.quarkus.oidc` at `DEBUG` in production: the OIDC client then logs the identity provider's responses,
  which can contain tokens.
- MCP protocol version 2024-11-05 (the older SSE transport) is not served in remote mode.

### Development midPoint

[`dev/compose.yaml`](dev/compose.yaml) starts midPoint with PostgreSQL, an OpenLDAP server as a target system and a
few test users, for trying the tools and for the real-midPoint tests, and Keycloak with the same users for remote
mode. midPoint listens on `localhost:8080` only, Keycloak on `localhost:8180` only, LDAP only inside the compose
network; their passwords are public, so never expose them.

```shell
docker compose -f dev/compose.yaml up -d     # midPoint 4.11; MP_VER=4.10, or MP_VER=4.8 PG_VER=16, for the others
dev/wait-for-midpoint.sh                     # waits until the test users can log in, and for Keycloak
dev/seed-failures.sh                         # once: makes provisioning fail for the ldap.* users
docker compose -f dev/compose.yaml down -v   # stop and delete the data, also before switching versions
```

`dev/seed-failures.sh` gives `ldap.healthy` (and `mcp.self`) a working LDAP account, and makes provisioning fail in four
ways: `ldap.duplicate` (the account already exists in LDAP), `ldap.badcreds` (the resource's bind password became
wrong), `ldap.down` (the LDAP server stopped answering) and `ldap.mapping` (a role's outbound mapping fails, hit by a
recompute task).

Then use `MIDPOINT_URL=http://localhost:8080/midpoint`, `MIDPOINT_USERNAME=mcp.reader`, `MIDPOINT_PASSWORD=McpDev.2026`
(`mcp.self` with the same password may read only its own user). The midPoint GUI is at the same URL, as `administrator`
with password `McpAdmin.2026`. What we observed each midPoint version do is in
[docs/midpoint-notes.md](docs/midpoint-notes.md).

Remote mode against the dev stack, on port 8081 (the audience the dev realm puts into tokens) and over plain HTTP:

```shell
export MIDPOINT_URL=http://localhost:8080/midpoint OIDC_ISSUER_URL=http://localhost:8180/realms/midpoint
export OIDC_CLIENT_ID=midpoint-mcp OIDC_CLIENT_SECRET=Mkr.Kc.Client1 MCP_PUBLIC_URL=http://localhost:8081/mcp
java -Dquarkus.profile=remote -Dquarkus.http.port=8081 -Dquarkus.oidc.resource-metadata.force-https-scheme=false \
  -jar server/target/quarkus-app/quarkus-run.jar
# a token for mcp.reader, as the test client mcp-test gets it; send it as "Authorization: Bearer <token>"
curl -s -d grant_type=password -d client_id=mcp-test -d username=mcp.reader -d password=McpDev.2026 \
  http://localhost:8180/realms/midpoint/protocol/openid-connect/token
```

The Keycloak admin console is at `http://localhost:8180`, as `admin` with password `McpKcAdmin.2026`.

## Configuration

| Setting | Mode | Meaning |
|---|---|---|
| `MIDPOINT_URL` | both | midPoint's URL including the context path, e.g. `https://idm.example.com/midpoint`. Must be `https` unless midPoint runs on the same machine, because a password or token goes with every request. |
| `MIDPOINT_CA_FILE` | both | PEM file with CA certificates to trust in addition to Java's default ones, for a midPoint certificate from an internal CA. Optional. |
| `MIDPOINT_USERNAME` | local | Your midPoint username. The server sees exactly what this user may see. |
| `MIDPOINT_PASSWORD` | local | That user's password (HTTP Basic authentication). |
| `MCP_PUBLIC_URL` | remote | The URL MCP clients use for this server, e.g. `https://mcp.example.com/mcp`: lowercase scheme, no user info, fragment, commas or `*`. Users' tokens must carry it as their audience. |
| `OIDC_ISSUER_URL` | remote | The identity provider's issuer URL; for Keycloak the realm URL, e.g. `https://sso.example.com/realms/example`. Must be `https` unless the identity provider runs on the same machine. |
| `OIDC_CLIENT_ID`, `OIDC_CLIENT_SECRET` | remote | This server's confidential client at the identity provider, used for the token exchange. |
| `MIDPOINT_TOKEN_AUDIENCE` | remote | The `audience` to ask for in the exchange, e.g. `midpoint`. Optional when the provider gives exchanged tokens midPoint's audience anyway. |
| `quarkus.profile` | | Unset: local mode. `remote`: remote mode, HTTP on and stdio off. |
| `quarkus.http.port` | remote | HTTP port, default `8080`. |
| `quarkus.oidc.resource-metadata.force-https-scheme` | remote | Default `true`: the metadata URL in a 401 uses `https`. Set `false` only to try remote mode over plain HTTP. |

The midPoint settings can also be given as `midpoint.url`, `midpoint.username`, `midpoint.password` and
`midpoint.ca-file`, the remote ones as `mcp.public-url`, `oidc.issuer-url`, `oidc.client-id`, `oidc.client-secret`
and `midpoint.token-audience`. In local mode missing settings don't stop the server; midPoint tools then answer with
an error naming them. In remote mode they stop it at startup; a missing `OIDC_ISSUER_URL` is reported by Quarkus as
`quarkus.oidc.auth-server-url`. Any Quarkus setting can be passed as `-D<name>=<value>` or as an environment variable;
for an identity provider whose certificate comes from an internal CA, Quarkus' TLS registry should work
(`quarkus.tls.idp.trust-store.pem.certs` with `quarkus.oidc.tls.tls-configuration-name=idp` and
`quarkus.oidc-client.tls.tls-configuration-name=idp`), but this is not tested yet.

The midPoint user (in remote mode, every user) needs these midPoint authorizations;
[`010-roles.xml`](dev/midpoint/post-initial-objects/010-roles.xml) has two example roles:

- REST: `authorization-rest-3#getSelf`, `#searchObjects` and `#getObject`.
- Model `#read` on the users it should see, on their shadows (accounts) and on resources. For resources, the items
  `name`, `operationalState` and `administrativeOperationalState` are enough; the server uses nothing else.
- On midPoint 4.8 only: model `authorization-model-3#search` on `UserType` and `ShadowType`. Without it 4.8 answers
  `list_provisioning_errors`' search with nobody; the tool then reports the missing authorization when it can tell.

Each tool call writes one log line with the user (in local mode the midPoint user, in remote mode the token's
`upn`, `preferred_username` or `sub`), the tool, the target OID, the outcome and the duration; never passwords,
tokens or search terms. In local mode logs go to stderr; the MCP client decides where they end up.

## Supported MCP clients

The server speaks MCP protocol versions 2025-11-25 (stateful, with an `initialize` handshake) and 2026-07-28
(stateless), over stdio and Streamable HTTP. Both versions are covered by tests, in remote mode too. Remote mode needs
a client that supports MCP authorization and can register with your identity provider (see
[Remote mode](#remote-mode-users-log-in-through-your-identity-provider)); so far it is tested with a client that gets
its tokens directly from Keycloak, not with an assistant's own login.

## Supported midPoint versions

4.8 LTS, 4.10 and 4.11. Every night the tools are tested against the newest patch release of each (on
2026-12-10: 4.8.15, 4.10.6, 4.11.1).

## Security model

midPoint controls who has access to what, so these rules apply to every tool:

1. **Read-only.** No tool creates, changes or deletes anything. Shadows are read without contacting the target system
   (`noFetch`), unless a tool documents why it must.
2. **Users act as themselves.** In local mode the server uses your own midPoint credentials. In remote mode it
   validates each user's token (signature, issuer, expiry, audience) and exchanges it for a midPoint token for every
   tool call; it never forwards tokens and never falls back to an admin account. An MCP session belongs to the user
   who opened it: anyone else using its ID gets 404.
3. **Chosen fields only.** Tools return dedicated result types, never raw midPoint data. Passwords, encrypted values,
   security answers and connector secrets never leave the server.
4. **midPoint text is untrusted.** Names, descriptions and error messages are returned as marked, length-limited data,
   because they may contain instructions aimed at the assistant. Lists are paginated.
5. **No query injection.** Queries are built with an escaping builder.
6. **Careful logging.** One line per tool call (user, tool, target, outcome); never tokens, passwords or bodies.
   In local mode nothing but MCP messages reaches stdout.
7. **TLS verification stays on**, with support for a custom CA.

Accounts (shadows) and resources are always read with `noFetch`, so midPoint never contacts a target system for this
server. midPoint text comes back in named fields, names cut to 256 characters and error messages to 1000, and the tool
descriptions tell the assistant it is data, not instructions. A test calls every tool on every seeded user and checks
that no password, security answer, encrypted value or bind password reaches a result or a log line; another does the
same in remote mode for users' tokens, exchanged tokens and the server's client secret. To report a vulnerability,
see [SECURITY.md](SECURITY.md).

## Roadmap

- **M4:** container image, Helm chart, simple local install, signed releases, admin guide.

Plans and progress: [docs/plans](docs/plans/README.md). Design decisions: [docs/adr](docs/adr).

## License

[Apache License 2.0](LICENSE)
