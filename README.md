# midpoint-mcp

An [MCP](https://modelcontextprotocol.io) server that lets AI assistants such as Claude answer questions about your
[midPoint](https://evolveum.com/midpoint/), starting with "why did provisioning fail for this user?".
You run it yourself, next to your own midPoint. It only reads data.

This project is not affiliated with or endorsed by Evolveum. midPoint is a trademark of Evolveum.

## Status

Early development (milestone M0). The server starts in both modes and has one tool, `ping`, which checks that the
server is running and does not contact midPoint. There are no midPoint tools yet; see [Roadmap](#roadmap).

## Requirements

- JDK 25. Both `JAVA_HOME` and the `java` that starts the server must be JDK 25.
- Nothing else: the Maven wrapper downloads Maven.

## Build

```shell
./mvnw verify        # Windows PowerShell: .\mvnw.cmd verify
```

This checks formatting, runs the tests (including `ping` over MCP via HTTP and via stdio) and builds
`server/target/quarkus-app/`. Run `./mvnw spotless:apply` to fix formatting.

## Run

### Local mode: Claude Code starts the server over stdio

The assistant starts the server as a child process and talks to it over stdin/stdout. No network port is opened.

1. Build as above.
2. Register the server with Claude Code, using the absolute path to the jar (and to a JDK 25 `java` if the one on
   your `PATH` is older):

   ```shell
   claude mcp add --transport stdio --scope user midpoint-mcp -- java -jar /absolute/path/to/midpoint-mcp/server/target/quarkus-app/quarkus-run.jar
   ```

   `--scope user` makes it available in all your projects; leave it out to add it to the current project only.
   Without the CLI, add the same command to a project's `.mcp.json`:

   ```json
   {
     "mcpServers": {
       "midpoint-mcp": {
         "command": "java",
         "args": ["-jar", "/absolute/path/to/midpoint-mcp/server/target/quarkus-app/quarkus-run.jar"]
       }
     }
   }
   ```

3. Start Claude Code, check with `/mcp` (or `claude mcp list`) that `midpoint-mcp` is connected, and ask it to call
   the `ping` tool. It answers `{"message":"pong"}`.

### Remote mode: MCP over HTTP

```shell
java -Dquarkus.profile=remote -jar server/target/quarkus-app/quarkus-run.jar
```

The MCP endpoint is `http://localhost:8080/mcp` (Streamable HTTP). **Remote mode has no authentication yet** and
listens on all interfaces: run it only on a machine you trust, and don't expose it.

## Configuration

| Setting | Default | Meaning |
|---|---|---|
| `quarkus.profile` | (none) = local mode | `remote` switches to HTTP and turns stdio off |
| `quarkus.http.port` | `8080` | HTTP port in remote mode |

Any Quarkus setting can be passed as `-D<name>=<value>` or as an environment variable. midPoint connection settings
arrive with the first midPoint tools.

## Supported MCP clients

The server speaks MCP protocol versions 2025-11-25 (stateful, with an `initialize` handshake) and 2026-07-28
(stateless), over stdio and Streamable HTTP. Both versions are covered by tests.

## Supported midPoint versions

Targeted: 4.8 LTS, 4.10 and 4.11. Nothing is tested against midPoint yet.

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

Today only `ping` exists, so rules 2–5 and 7 have nothing to act on yet. To report a vulnerability, see [SECURITY.md](SECURITY.md).

## Roadmap

- **M1:** `whoami` and `find_user` against a real midPoint in local mode; a Docker Compose midPoint for development.
- **M2:** provisioning diagnosis: a user's access and accounts, recent provisioning errors, explaining one failure.
- **M3:** remote mode with OIDC login and token exchange, tested with Keycloak.
- **M4:** container image, Helm chart, simple local install, signed releases, admin guide.

Plans and progress: [docs/plans](docs/plans/README.md). Design decisions: [docs/adr](docs/adr).

## License

[Apache License 2.0](LICENSE)
