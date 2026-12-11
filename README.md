# midpoint-mcp

An [MCP](https://modelcontextprotocol.io) server that lets AI assistants such as Claude answer questions about your
[midPoint](https://evolveum.com/midpoint/), starting with "why did provisioning fail for this user?".
You run it yourself, next to your own midPoint. It only reads data.

This project is not affiliated with or endorsed by Evolveum. midPoint is a trademark of Evolveum.

## Status

Early development (milestone M2). In local mode the assistant can find users, show what access and accounts they
have, list recent provisioning errors and explain why provisioning failed for a user. Remote mode comes next, see
[Roadmap](#roadmap).

| Tool | What it does |
|---|---|
| `whoami` | The midPoint user the server acts as: OID, username, full name, e-mail. |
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

midPoint tools work in local mode only. Remote mode has no per-user login yet, so there they answer with an error.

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

### Remote mode: MCP over HTTP

```shell
java -Dquarkus.profile=remote -jar server/target/quarkus-app/quarkus-run.jar
```

The MCP endpoint is `http://localhost:8080/mcp` (Streamable HTTP). **Remote mode has no authentication yet** and
listens on all interfaces: run it only on a machine you trust, and don't expose it. Only `ping` works there for now.

### Development midPoint

[`dev/compose.yaml`](dev/compose.yaml) starts midPoint with PostgreSQL, an OpenLDAP server as a target system and a
few test users, for trying the tools and for the real-midPoint tests. It also starts Keycloak on `localhost:8180` with
the same test users, for the remote mode in progress (plan 0004); midPoint's REST already accepts its tokens.
midPoint listens on `localhost:8080` only, LDAP only inside the compose network; their passwords are public, so never
expose them.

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

## Configuration

| Setting | Default | Meaning |
|---|---|---|
| `MIDPOINT_URL` | (none) | midPoint's URL including the context path, e.g. `https://idm.example.com/midpoint`. Must be `https` unless midPoint runs on the same machine, because the password goes with every request. |
| `MIDPOINT_USERNAME` | (none) | Your midPoint username. The server sees exactly what this user may see. |
| `MIDPOINT_PASSWORD` | (none) | That user's password (HTTP Basic authentication). |
| `MIDPOINT_CA_FILE` | (none) | PEM file with CA certificates to trust in addition to Java's default ones, for a midPoint certificate from an internal CA. |
| `quarkus.profile` | (none) = local mode | `remote` switches to HTTP and turns stdio off |
| `quarkus.http.port` | `8080` | HTTP port in remote mode |

The midPoint settings can also be given as `midpoint.url`, `midpoint.username`, `midpoint.password` and
`midpoint.ca-file`. Missing settings don't stop the server; midPoint tools then answer with an error naming them. Any
Quarkus setting can be passed as `-D<name>=<value>` or as an environment variable.

The midPoint user needs these midPoint authorizations; [`010-roles.xml`](dev/midpoint/post-initial-objects/010-roles.xml)
has two example roles:

- REST: `authorization-rest-3#getSelf`, `#searchObjects` and `#getObject`.
- Model `#read` on the users it should see, on their shadows (accounts) and on resources. For resources, the items
  `name`, `operationalState` and `administrativeOperationalState` are enough; the server uses nothing else.
- On midPoint 4.8 only: model `authorization-model-3#search` on `UserType` and `ShadowType`. Without it 4.8 answers
  `list_provisioning_errors`' search with nobody; the tool then reports the missing authorization when it can tell.

Each tool call writes one log line with the midPoint user, the tool, the target OID, the outcome and the duration;
never passwords or search terms. In local mode logs go to stderr; the MCP client decides where they end up.

## Supported MCP clients

The server speaks MCP protocol versions 2025-11-25 (stateful, with an `initialize` handshake) and 2026-07-28
(stateless), over stdio and Streamable HTTP. Both versions are covered by tests.

## Supported midPoint versions

4.8 LTS, 4.10 and 4.11. Every night the tools are tested against the newest patch release of each (on
2026-12-10: 4.8.15, 4.10.6, 4.11.1).

## Security model

midPoint controls who has access to what, so these rules apply to every tool:

1. **Read-only.** No tool creates, changes or deletes anything. Shadows are read without contacting the target system
   (`noFetch`), unless a tool documents why it must.
2. **Users act as themselves.** In local mode the server uses your own midPoint credentials. Remote mode will validate
   each user's token and exchange it for a midPoint token; it never forwards tokens and never falls back to an admin account.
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
that no password, security answer, encrypted value or bind password reaches a result or a log line. To report a
vulnerability, see [SECURITY.md](SECURITY.md).

## Roadmap

- **M3:** remote mode with OIDC login and token exchange, tested with Keycloak.
- **M4:** container image, Helm chart, simple local install, signed releases, admin guide.

Plans and progress: [docs/plans](docs/plans/README.md). Design decisions: [docs/adr](docs/adr).

## License

[Apache License 2.0](LICENSE)
