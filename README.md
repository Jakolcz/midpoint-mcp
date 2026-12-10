# midpoint-mcp

An [MCP](https://modelcontextprotocol.io) server that lets AI assistants such as Claude answer questions about your
[midPoint](https://evolveum.com/midpoint/), starting with "why did provisioning fail for this user?".
You run it yourself, next to your own midPoint. It only reads data.

This project is not affiliated with or endorsed by Evolveum. midPoint is a trademark of Evolveum.

## Status

Early development (milestone M1). In local mode the assistant can ask midPoint who you are and find users; provisioning
diagnosis comes next, see [Roadmap](#roadmap).

| Tool | What it does |
|---|---|
| `whoami` | The midPoint user the server acts as: OID, username, full name, e-mail. |
| `find_user` | Users whose username, full name or e-mail contains a text, ignoring case and accents; paged, sorted by username. |
| `ping` | Checks that the server is running; does not contact midPoint. |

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

Tests against a real midPoint need the [development midPoint](#development-midpoint) running, then:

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

[`dev/compose.yaml`](dev/compose.yaml) starts midPoint with PostgreSQL and a few test users, for trying the tools and
for the real-midPoint tests. It listens on `localhost:8080` only; its passwords are public, so never expose it.

```shell
docker compose -f dev/compose.yaml up -d     # midPoint 4.11; MP_VER=4.10, or MP_VER=4.8 PG_VER=16, for the others
dev/wait-for-midpoint.sh                     # waits until the test users can log in
docker compose -f dev/compose.yaml down -v   # stop and delete the data, also before switching versions
```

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
`midpoint.ca-file`. Missing settings don't stop the server; midPoint tools then answer with an error naming them. The
midPoint user needs REST access in midPoint (the `authorization-rest-3#getSelf` and `#searchObjects` actions) and read
access to the users it should find. Any Quarkus setting can be passed as `-D<name>=<value>` or as an environment
variable.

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

Today's tools read users only, no shadows, so rule 1's `noFetch` has nothing to act on yet. midPoint text comes back in
named fields, cut to 256 characters, and the tool descriptions tell the assistant it is data, not instructions. To
report a vulnerability, see [SECURITY.md](SECURITY.md).

## Roadmap

- **M2:** provisioning diagnosis: a user's access and accounts, recent provisioning errors, explaining one failure.
- **M3:** remote mode with OIDC login and token exchange, tested with Keycloak.
- **M4:** container image, Helm chart, simple local install, signed releases, admin guide.

Plans and progress: [docs/plans](docs/plans/README.md). Design decisions: [docs/adr](docs/adr).

## License

[Apache License 2.0](LICENSE)
