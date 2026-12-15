# midpoint-mcp

An [MCP](https://modelcontextprotocol.io) server that lets AI assistants such as Claude answer questions about your
[midPoint](https://evolveum.com/midpoint/), starting with "why did provisioning fail for this user?".
You run it yourself, next to your own midPoint. It only reads data.

This project is not affiliated with or endorsed by Evolveum. midPoint is a trademark of Evolveum.

## Status

Early development; the first release is 0.1.0. The assistant can find users, show what access and accounts they have,
list recent provisioning errors and explain why provisioning failed for a user. It works in local mode (the assistant
starts the server, which uses your own midPoint credentials) and in remote mode (a company hosts it, and users log in
through the company's identity provider).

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

## Install

There are two ways to run the server:

- **Local mode:** your assistant starts it on your computer, and it uses your own midPoint username and password.
- **Remote mode:** your company hosts one server, and users log in through the company's identity provider.

### Local mode

You need either Java 25 or Docker. The examples are for Claude Code; use your midPoint URL (with the context path) and
your own midPoint credentials.

**With Java 25:** download `midpoint-mcp-0.1.0.zip` from the
[release page](https://github.com/Jakolcz/midpoint-mcp/releases), unpack it, and register it with the absolute path:

```shell
claude mcp add --transport stdio --scope user --env MIDPOINT_URL=https://idm.example.com/midpoint --env MIDPOINT_USERNAME=jdoe --env MIDPOINT_PASSWORD=your-password midpoint-mcp -- java -jar /absolute/path/to/midpoint-mcp-0.1.0/quarkus-run.jar
```

If the `java` on your `PATH` is older, give the full path of a Java 25 one.

**With Docker:**

```shell
claude mcp add --transport stdio --scope user --env MIDPOINT_URL=https://idm.example.com/midpoint --env MIDPOINT_USERNAME=jdoe --env MIDPOINT_PASSWORD=your-password midpoint-mcp -- docker run -i --rm -e MIDPOINT_URL -e MIDPOINT_USERNAME -e MIDPOINT_PASSWORD ghcr.io/jakolcz/midpoint-mcp:0.1.0
```

In a container, `localhost` is the container itself, so use the Java way for a midPoint on your own computer. For a
certificate from an internal CA, add `-v /path/to/ca.pem:/ca.pem:ro -e MIDPOINT_CA_FILE=/ca.pem` before the image name.

`--scope user` stores the entry in your user configuration and makes it available in all your projects. Keep it that
way: a project's `.mcp.json` is usually committed, and the password doesn't belong there. The same entry as JSON, for
clients configured by file:

```json
{
  "mcpServers": {
    "midpoint-mcp": {
      "command": "java",
      "args": ["-jar", "/absolute/path/to/midpoint-mcp-0.1.0/quarkus-run.jar"],
      "env": {
        "MIDPOINT_URL": "https://idm.example.com/midpoint",
        "MIDPOINT_USERNAME": "jdoe",
        "MIDPOINT_PASSWORD": "your-password"
      }
    }
  }
}
```

Then start Claude Code, check with `/mcp` (or `claude mcp list`) that `midpoint-mcp` is connected, and ask it who you
are in midPoint. It calls `whoami` and answers with your midPoint user.

### Remote mode

The [admin guide](docs/admin-guide.md) has everything: the identity provider, midPoint, installing with Helm, Docker or
the zip, HTTPS, and connecting Claude, also when your server can't be reachable from the internet. In short:

```shell
helm install midpoint-mcp oci://ghcr.io/jakolcz/charts/midpoint-mcp --version 0.1.0 -f values.yaml
```

Each user's token is checked and exchanged at the identity provider for a midPoint token, so every midPoint call acts as
that user ([ADR 0006](docs/adr/0006-remote-login.md)). The identity provider must support OAuth 2.0 token exchange
(RFC 8693); tested with Keycloak 26.8.

### Verify a release

The zip, the image and the chart carry signed proof that this repository's release workflow built them, and the zip and
the image an SBOM. For example, with the [GitHub CLI](https://cli.github.com):

```shell
gh attestation verify midpoint-mcp-0.1.0.zip -R Jakolcz/midpoint-mcp
gh attestation verify oci://ghcr.io/jakolcz/midpoint-mcp:0.1.0 -R Jakolcz/midpoint-mcp
gh release verify v0.1.0 -R Jakolcz/midpoint-mcp
```

## Build from source

You need JDK 25, both as `JAVA_HOME` and as the `java` that starts the server. The Maven wrapper downloads the rest.

```shell
./mvnw verify        # Windows PowerShell: .\mvnw.cmd verify
```

This checks formatting, runs the tests (the tools over MCP via HTTP and via stdio, against recorded midPoint responses)
and builds `server/target/quarkus-app/`. Register its `quarkus-run.jar` as [above](#local-mode), or build the image
with `docker build -t midpoint-mcp server`. Run `./mvnw spotless:apply` to fix formatting.

Tests against a real midPoint need the [development midPoint](#development-midpoint) running and seeded, then:

```shell
./mvnw verify -Pmidpoint-it
```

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

For local mode. Remote mode's settings are in the [admin guide](docs/admin-guide.md#settings).

| Setting | Meaning |
|---|---|
| `MIDPOINT_URL` | midPoint's URL including the context path, e.g. `https://idm.example.com/midpoint`. Must be `https` unless midPoint runs on the same machine, because your password goes with every request. |
| `MIDPOINT_USERNAME` | Your midPoint username. The server sees exactly what this user may see. |
| `MIDPOINT_PASSWORD` | That user's password (HTTP Basic authentication). |
| `MIDPOINT_CA_FILE` | PEM file with CA certificates to trust in addition to Java's default ones, for a midPoint certificate from an internal CA. Optional. |

They can also be given as `midpoint.url`, `midpoint.username`, `midpoint.password` and `midpoint.ca-file`. Missing
settings don't stop the server in local mode; midPoint tools then answer with an error naming them. Any Quarkus setting
can be passed as `-D<name>=<value>` or as an environment variable.

In both modes the midPoint user needs certain authorizations: see
[section 2 of the admin guide](docs/admin-guide.md#2-midpoint).

Each midPoint tool call writes one log line with the user (in local mode the midPoint user, in remote mode the token's
`upn`, `preferred_username` or `sub`), the tool, the target OID, the outcome and the duration; never passwords,
tokens or search terms. In local mode logs go to stderr; the MCP client decides where they end up.

## Supported MCP clients

The server speaks MCP protocol versions 2025-11-25 (stateful, with an `initialize` handshake) and 2026-07-28
(stateless), over stdio and Streamable HTTP. Both versions are covered by tests, in remote mode too. Remote mode needs
a client that supports MCP authorization and that your identity provider knows (see the
[admin guide](docs/admin-guide.md#5-connect-claude)); so far it is tested with a client that gets its tokens directly
from Keycloak, not with an assistant's own login. It doesn't serve the older SSE transport (2024-11-05).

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
6. **Careful logging.** One line per midPoint tool call (user, tool, target, outcome); never tokens, passwords or
   bodies. In local mode nothing but MCP messages reaches stdout.
7. **TLS verification stays on**, with support for a custom CA.

Accounts (shadows) and resources are always read with `noFetch`, so midPoint never contacts a target system for this
server. midPoint text comes back in named fields, names cut to 256 characters and error messages to 1000, and the tool
descriptions tell the assistant it is data, not instructions. A test calls every tool on every seeded user and checks
that no password, security answer, encrypted value or bind password reaches a result or a log line; another does the
same in remote mode for users' tokens, exchanged tokens and the server's client secret. To report a vulnerability,
see [SECURITY.md](SECURITY.md).

## Roadmap

Nothing is scheduled after 0.1.0. Ideas that wait for someone to ask: a one-click package for Claude Desktop, several
replicas in remote mode, and identity providers without RFC 8693, such as Entra ID.

Plans and progress: [docs/plans](docs/plans/README.md). Design decisions: [docs/adr](docs/adr).

## License

[Apache License 2.0](LICENSE)
