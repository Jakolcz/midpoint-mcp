# Admin guide

For the people who run midpoint-mcp for a company, in **remote mode**: one server over HTTP, users log in through your
identity provider, and every midPoint call acts as the user who asked. For one person on their own machine, local mode
is enough; see the [README](../README.md).

- [How a call works](#how-a-call-works)
- [1. Identity provider](#1-identity-provider)
- [2. midPoint](#2-midpoint)
- [3. Install the server](#3-install-the-server)
- [4. HTTPS and the reverse proxy](#4-https-and-the-reverse-proxy)
- [5. Connect Claude](#5-connect-claude)
- [Settings](#settings)
- [Audit log](#audit-log)
- [Upgrades](#upgrades)
- [Verify a release](#verify-a-release)
- [Troubleshooting](#troubleshooting)
- [Security checklist](#security-checklist)

The examples use version 0.1.0 and these names: the server at `https://mcp.example.com/mcp`, the identity provider at
`https://sso.example.com/realms/example`, midPoint at `https://idm.example.com/midpoint`.

## How a call works

1. The MCP client (for example Claude) gets an access token for this server from the identity provider and sends it
   with every request. Without a valid one the server answers 401 and names its metadata, which names the identity
   provider.
2. For each midPoint tool call, the server exchanges that token at the identity provider (RFC 8693) for one meant for
   midPoint, and calls midPoint with it.
3. midPoint checks that token and acts as the user it names, with that user's authorizations.

There is no shared midPoint account, and the server writes nothing to midPoint. Connections you need to allow:

| From | To | Why |
|---|---|---|
| MCP client | server, through your HTTPS proxy | the tools |
| MCP client and the user's browser | identity provider | login |
| server | identity provider | check tokens, exchange them |
| server | midPoint | REST API |
| midPoint | identity provider | the keys that tokens are signed with |

## 1. Identity provider

It must support OIDC with JWT access tokens that carry `sub`, and OAuth 2.0 token exchange (RFC 8693). Tested with
Keycloak 26.8. Identity providers without RFC 8693, such as Entra ID, don't work.

In Keycloak you need three kinds of clients. The development realm
[`midpoint-realm.json`](../dev/keycloak/midpoint-realm.json) has a working set to compare with.

1. **`midpoint`** stands for midPoint as an audience. Turn all login flows off; nobody logs in with it.
2. **`midpoint-mcp`** is this server. Turn client authentication and "Standard token exchange" on, and all login flows
   off. Add an Audience mapper with "Included Client Audience" `midpoint`. Its ID and secret are the server's
   `OIDC_CLIENT_ID` and `OIDC_CLIENT_SECRET`.
3. **The MCP client**, for example Claude ([section 5](#5-connect-claude)). Its access tokens need two Audience
   mappers:
   - "Included Custom Audience" with the exact value of `MCP_PUBLIC_URL`: this server accepts no other tokens;
   - "Included Client Audience" `midpoint-mcp`: Keycloak exchanges only tokens whose audience contains the client that
     asks.

   If several MCP clients log in, put both mappers into one client scope and give it to each of them.

This guide registers every MCP client by hand. Some clients can also register themselves, through Client ID Metadata
Documents or Dynamic Client Registration. They then need both mappers from a default client scope. We have not tested
that.

The access token must also carry the claim that holds the midPoint username, by default `preferred_username`.

## 2. midPoint

Supported versions: 4.8 LTS, 4.10 and 4.11.

**Let REST accept the identity provider's tokens.** In the security policy, add an `oidc` module and use it in the REST
sequence:

```xml
<!-- in authentication/modules -->
<oidc>
    <identifier>oidcResourceServer</identifier>
    <resourceServer>
        <jwt>
            <jwkSetUri>https://sso.example.com/realms/example/protocol/openid-connect/certs</jwkSetUri>
            <nameOfUsernameClaim>preferred_username</nameOfUsernameClaim>
        </jwt>
    </resourceServer>
</oidc>

<!-- in the sequence for channel …/channels-3#rest, beside httpBasic -->
<module>
    <identifier>oidcResourceServer</identifier>
    <order>1</order>
    <necessity>sufficient</necessity>
</module>
```

Give it the **same `order` as `httpBasic`**. With another order, midPoint answers every bearer request with HTTP 500.
A complete example is [`060-security-policy.xml`](../dev/midpoint/post-initial-objects/060-security-policy.xml).

**Users.** The claim is compared with the midPoint user's `name`. Everyone who uses the tools needs a midPoint user with
that name and these authorizations:

- REST: `authorization-rest-3#getSelf`, `#searchObjects` and `#getObject`.
- Model: `authorization-model-3#read` on the users they may see, on those users' shadows (accounts), and on resources.
  For resources the items `name`, `operationalState` and `administrativeOperationalState` are enough.
- On 4.8 only: also model `#search` on `UserType` and `ShadowType`. Without it, 4.8 finds no user with provisioning
  errors; `list_provisioning_errors` then reports the missing authorization when it can tell.

[`010-roles.xml`](../dev/midpoint/post-initial-objects/010-roles.xml) has two example roles: one that reads all users,
and one that reads only the user's own data.

**midPoint trusts every token its identity provider signs.** Its `oidc` module checks the signature and the expiry, not
the audience (seen on all three versions). So any token that any application got from the same realm works against
midPoint's REST API. This is true with or without midpoint-mcp. If it matters to you, use a realm of its own for
midPoint and this server.

## 3. Install the server

Three ways, all from the same build. The server needs no database and no storage.

### Helm

```shell
kubectl create namespace midpoint-mcp
kubectl -n midpoint-mcp create secret generic midpoint-mcp-oidc --from-file=client-secret=./client-secret.txt
helm install midpoint-mcp oci://ghcr.io/jakolcz/charts/midpoint-mcp --version 0.1.0 -n midpoint-mcp -f values.yaml
```

The file must hold the secret alone, without a line break at the end. `values.yaml`:

```yaml
mcpPublicUrl: https://mcp.example.com/mcp
oidc:
  issuerUrl: https://sso.example.com/realms/example
  clientId: midpoint-mcp
  existingSecret: midpoint-mcp-oidc
midpoint:
  url: https://idm.example.com/midpoint
ingress:
  enabled: true
  className: nginx
  tlsSecretName: mcp-example-com-tls
```

All values are described in [`values.yaml`](../charts/midpoint-mcp/values.yaml). The pod meets the `restricted` pod
security standard. The chart has no NetworkPolicy. We recommend one that lets only your ingress controller reach port
8080 and lets the pod reach only DNS, the identity provider and midPoint.

**Keep one replica.** MCP clients that use protocol version 2025-11-25 have a session, and it lives in the memory of one
pod. With more replicas, those clients need session affinity on the `Mcp-Session-Id` header. That is not tested. Version
2026-07-28 has no sessions.

### Docker

Put the settings into a file that only you can read, for example `midpoint-mcp.env`:

```properties
QUARKUS_PROFILE=remote
MCP_PUBLIC_URL=https://mcp.example.com/mcp
OIDC_ISSUER_URL=https://sso.example.com/realms/example
OIDC_CLIENT_ID=midpoint-mcp
OIDC_CLIENT_SECRET=...
MIDPOINT_URL=https://idm.example.com/midpoint
```

```shell
docker run -d --name midpoint-mcp --restart unless-stopped --read-only --tmpfs /tmp --cap-drop ALL --security-opt no-new-privileges --env-file midpoint-mcp.env -p 127.0.0.1:8080:8080 ghcr.io/jakolcz/midpoint-mcp:0.1.0
```

This publishes the port to the machine itself only, for a reverse proxy on the same machine. Without
`QUARKUS_PROFILE=remote` the image starts in local mode and opens no port. Podman should take the same options; that is
not tested.

### Zip

Needs Java 25. Unpack `midpoint-mcp-0.1.0.zip` from the
[release page](https://github.com/Jakolcz/midpoint-mcp/releases), set the same variables, and run
`java -jar midpoint-mcp-0.1.0/quarkus-run.jar`. Run it as a service under its own user.

### Certificates from an internal CA

**midPoint:** set `MIDPOINT_CA_FILE` to a PEM file with the CA. With Helm, put the file into a ConfigMap and set
`midpoint.caConfigMap` (and `caConfigMapKey`, if the key isn't `ca.crt`). These CAs are trusted in addition to Java's.

**Identity provider:** three Quarkus settings. They replace Java's CAs for this connection.

| Setting | Value |
|---|---|
| `quarkus.tls.idp.trust-store.pem.certs` | path of the PEM file |
| `quarkus.oidc.tls.tls-configuration-name` | `idp` |
| `quarkus.oidc-client.tls.tls-configuration-name` | `idp` |

As environment variables, use these names exactly as they are, with dots and dashes. Docker and Kubernetes allow that.
The usual form `QUARKUS_OIDC_CLIENT_TLS_…` doesn't work here: Quarkus reads it as another setting and the server doesn't
start. With the zip, pass them to `java` as `-D<name>=<value>` before `-jar`, because shells can't export such names.
With Helm, if the same CA signed both certificates:

```yaml
midpoint:
  caConfigMap: internal-ca
extraEnv:
  - name: quarkus.tls.idp.trust-store.pem.certs
    value: /etc/midpoint-mcp/midpoint-ca/ca.crt
  - name: quarkus.oidc.tls.tls-configuration-name
    value: idp
  - name: quarkus.oidc-client.tls.tls-configuration-name
    value: idp
```

## 4. HTTPS and the reverse proxy

The server speaks plain HTTP on port 8080. Put a reverse proxy or ingress in front of it that terminates TLS, and don't
make the port reachable in any other way. The proxy must route two paths to the server, unchanged:

- `/mcp`
- `/.well-known/oauth-protected-resource/mcp`

Nothing else needs to be reachable. The chart's Ingress routes exactly these two.

If your public URL has another path, for example `https://example.com/idm/mcp`, the proxy has to map `/idm/mcp` to the
server's `/mcp`, and the second path becomes `/.well-known/oauth-protected-resource/idm/mcp`. The chart's Ingress
supports only `/mcp`. We have not tested this.

Let the proxy **pass the original `Host` header on**. The server builds the metadata link in its 401 from it. Most
ingress controllers do this by default; nginx itself needs `proxy_set_header Host $host;`.

If your proxy can only send `X-Forwarded-Host`, set these four and make sure the proxy overwrites the header:

```properties
QUARKUS_HTTP_PROXY_PROXY_ADDRESS_FORWARDING=true
QUARKUS_HTTP_PROXY_ALLOW_X_FORWARDED=true
QUARKUS_HTTP_PROXY_ENABLE_FORWARDED_HOST=true
QUARKUS_HTTP_PROXY_TRUSTED_PROXIES=<the proxy's IP address>
```

The header is then used only when the request comes from that address.

Check from outside:

```shell
curl -si -X POST https://mcp.example.com/mcp
curl -s https://mcp.example.com/.well-known/oauth-protected-resource/mcp
```

The first answers 401 with
`www-authenticate: Bearer resource_metadata="https://mcp.example.com/.well-known/oauth-protected-resource/mcp"`. The
second names your `MCP_PUBLIC_URL` and your identity provider.

## 5. Connect Claude

Which way fits depends on whether your server may be reachable from the internet. What follows about Claude comes from
Anthropic's documentation as of 2026-12-14 and can change. **We have not tested a login from Claude itself**, only with
a client that gets its tokens from Keycloak directly.

| | Server reachable from | Works with |
|---|---|---|
| [A. Connector](#a-connector-in-claudeai-and-the-claude-apps) | the internet, or at least Anthropic's addresses | claude.ai, Claude Desktop, mobile apps |
| [B. Intranet](#b-claude-code-on-the-intranet) | your network | Claude Code |
| [C. Local mode](#c-local-mode-for-each-user) | no server | Claude Code, Claude Desktop |

### A. Connector in claude.ai and the Claude apps

Connectors are called from Anthropic's cloud, not from the user's computer. This is also true for Claude Desktop. A
server that only your network or VPN can reach doesn't work, even when the user's own computer can reach it.

What has to be reachable from Anthropic:

- the two paths from [section 4](#4-https-and-the-reverse-proxy), over HTTPS on port 443 (no other port works);
- **the identity provider too**: its metadata and its token endpoint. This is easy to miss.

If you don't want to open them to everyone, allow only Anthropic's outbound addresses, `160.79.104.0/21` and
`153.61.208.0/20` ([current list](https://platform.claude.com/docs/en/api/ip-addresses)). All of Anthropic's customers
share these addresses, so they narrow the access but don't replace the login. Users' browsers still need to reach the
identity provider's login page, which can stay internal.

In Keycloak, create a client for Claude:

- client authentication on, only the standard flow (authorization code) on, PKCE method `S256`;
- the only valid redirect URI: `https://claude.ai/api/mcp/auth_callback`;
- the two Audience mappers from [section 1](#1-identity-provider).

Then an owner of your Claude organization adds a custom connector. Enter exactly your `MCP_PUBLIC_URL`, choose "Your own
OAuth client" as the sign-in method, and enter the client's ID and secret. Each user then connects and logs in as
themself.

Claude asks for the `offline_access` scope if the identity provider lists it, which Keycloak does. Claude then stays
connected through a refresh token that outlives the user's login session. Limit its lifetime in the realm's settings if
your rules require it.

### B. Claude Code on the intranet

Claude Code runs on the user's computer. Anthropic's documentation implies, but doesn't say outright, that it also
connects to remote MCP servers from there. If so, a server and an identity provider on your intranet are enough. Try it
with one user first.

In Keycloak, create a client without client authentication, with the standard flow, PKCE `S256`, the redirect URI
`http://localhost:8765/callback`, and the two Audience mappers. Each user then runs this once and logs in with `/mcp`
inside Claude Code:

```shell
claude mcp add --transport http --client-id claude-code --callback-port 8765 midpoint-mcp https://mcp.example.com/mcp
```

### C. Local mode for each user

Without any server to host, each user runs midpoint-mcp on their own computer, with their own midPoint username and
password. See the [README](../README.md). Only midPoint's REST API must be reachable from there. The price is that
midPoint passwords sit in each user's client configuration, there is no single sign-on, and each user updates on their
own.

Whichever way you choose: what the tools return goes to the AI model the user talks to. That includes names, e-mail
addresses, access and error messages from midPoint, as far as the user may see them. Check that this fits your company's
rules.

## Settings

| Environment variable | Helm value | Meaning |
|---|---|---|
| `QUARKUS_PROFILE` | set by the chart | `remote`. Without it the server runs in local mode. |
| `MCP_PUBLIC_URL` | `mcpPublicUrl` | The URL MCP clients use. Tokens must carry exactly this value as their audience. |
| `OIDC_ISSUER_URL` | `oidc.issuerUrl` | The identity provider's issuer URL. Must be `https`, unless it runs on the same machine. |
| `OIDC_CLIENT_ID` | `oidc.clientId` | This server's client at the identity provider. |
| `OIDC_CLIENT_SECRET` | `oidc.existingSecret`, `oidc.existingSecretKey` | Its secret. The chart only takes the name of a Secret. |
| `MIDPOINT_URL` | `midpoint.url` | midPoint's URL with the context path. Must be `https`, unless it runs on the same machine. |
| `MIDPOINT_TOKEN_AUDIENCE` | `midpoint.tokenAudience` | Optional: the audience to ask for in the exchange, e.g. `midpoint`. |
| `MIDPOINT_CA_FILE` | `midpoint.caConfigMap`, `midpoint.caConfigMapKey` | Optional: PEM file with extra CAs for midPoint. |
| any Quarkus setting | `extraEnv` | For example `QUARKUS_HTTP_PORT` outside Kubernetes. |

A missing or unusable setting stops the server at startup. So does `MIDPOINT_USERNAME` or `MIDPOINT_PASSWORD`, because
remote mode has no shared account.

## Audit log

Every midPoint tool call writes one line to the log, in the category `dev.kolacek.midpoint.mcp.audit`:

```text
tool=whoami user=mcp.reader target=- outcome=midpoint-unreachable durationMs=4078
```

`user` is the token's `upn`, `preferred_username` or `sub`, whichever comes first. `target` is the OID the call was
about. `outcome` is one of:

| Outcome | Meaning |
|---|---|
| `ok` | The call returned a result. |
| `rejected` | The server refused the arguments. |
| `exchange-failed` | The identity provider didn't exchange the token; midPoint was not called. |
| `midpoint-unauthorized`, `midpoint-forbidden`, `midpoint-not_found` | midPoint answered 401, 403 or 404. |
| `midpoint-unreachable`, `midpoint-tls` | No connection to midPoint, or its certificate was refused. |
| `midpoint-server_error`, `midpoint-unexpected_response` | midPoint failed, or something other than midPoint answered. |
| `error` | An unexpected error in the server. |

The log never holds tokens, passwords, search terms or results. Keep it that way: don't set `io.quarkus.oidc` to
`DEBUG` in production, because the identity provider's answers, with tokens in them, are then logged.

## Upgrades

Read the [changelog](../CHANGELOG.md), then change the version: `helm upgrade` with the new `--version`, a new
container, or the new zip. There is no data to migrate, and you can go back the same way.

A restart ends the sessions of clients that use protocol version 2025-11-25. They get 404 and have to open a new
session.

## Verify a release

The zip, the image and the chart carry signed proof that this repository's release workflow built them. With the
[GitHub CLI](https://cli.github.com):

```shell
gh attestation verify midpoint-mcp-0.1.0.zip -R Jakolcz/midpoint-mcp
gh attestation verify oci://ghcr.io/jakolcz/midpoint-mcp:0.1.0 -R Jakolcz/midpoint-mcp
gh attestation verify oci://ghcr.io/jakolcz/charts/midpoint-mcp:0.1.0 -R Jakolcz/midpoint-mcp
```

Each release also has an SBOM, `midpoint-mcp-0.1.0.cdx.json` (CycloneDX), with the server's libraries. The image has its
own, which also covers the operating system packages and Java:

```shell
docker buildx imagetools inspect ghcr.io/jakolcz/midpoint-mcp:0.1.0 --format "{{json .SBOM}}"
```

## Troubleshooting

Start with the server's log. The image has no shell, so `kubectl exec` doesn't work in it; `kubectl debug` does.

### The server doesn't start

| Log | What to do |
|---|---|
| `Remote mode needs …` | Set the variables it names. |
| `'quarkus.oidc.auth-server-url' property must be configured` | Set `OIDC_ISSUER_URL`. |
| `'quarkus.oidc-client.client-id' property must be configured` | Set `OIDC_CLIENT_ID`. |
| `'quarkus.oidc.client.auth-server-url' property must be configured` | A variable starts with `QUARKUS_OIDC_CLIENT_`. Use the [names with dots and dashes](#certificates-from-an-internal-ca). |
| `Remote mode does not use MIDPOINT_USERNAME or MIDPOINT_PASSWORD` | Unset both. |
| `MCP_PUBLIC_URL must be the absolute http or https URL …`, `OIDC_ISSUER_URL must use https …` | Correct the URL. |
| `The midPoint connection settings are invalid: …` | Correct `MIDPOINT_URL`, or the CA file it names. |
| `Invalid PEM trusted certificates configuration for certificate 'idp'` | The path in `quarkus.tls.idp.trust-store.pem.certs` doesn't lead to a PEM file. |
| `Unable to create folder at path '/tmp/vertx-cache…'` | Give the container a writable `/tmp`. |

### Clients can't connect or log in

| Symptom | Cause and fix |
|---|---|
| `/mcp` answers 500, the metadata path 404 | The server has not reached the identity provider since it started. The log says why after `OIDC Server is not available`. `PKIX path building failed` means an [unknown CA](#certificates-from-an-internal-ca). Once the identity provider is reachable, the next request to `/mcp` fixes it; no restart is needed. |
| 401 although the user logged in | The log says why after `Token verification has failed`. `No Audience (aud) claim present`, or an audience that doesn't match: the MCP client lacks the Audience mapper with `MCP_PUBLIC_URL`. |
| The client looks for the metadata on an internal host name | The proxy doesn't pass the `Host` header on ([section 4](#4-https-and-the-reverse-proxy)). |
| 404 on `/mcp` for a client that worked before | Its session ended: the server restarted, or the session was unused for 30 minutes. Reconnect. |
| A Claude connector can't connect, but a browser can | The server or the identity provider isn't reachable from Anthropic's addresses ([section 5 A](#a-connector-in-claudeai-and-the-claude-apps)). |

### A tool answers with an error

| Message | Cause and fix |
|---|---|
| `The identity provider did not exchange the user's token …` | Wrong client secret, "Standard token exchange" is off, the user's token lacks the audience `midpoint-mcp`, or `MIDPOINT_TOKEN_AUDIENCE` names an audience the client has no mapper for. The identity provider's log says which. |
| `midPoint rejected the exchanged token (HTTP 401) …` | No `oidc` module in midPoint's REST sequence, midPoint can't fetch the identity provider's keys, or there is no midPoint user with that name. |
| `midPoint refused the request (HTTP 403) …` | The user lacks an [authorization](#2-midpoint). |
| `midPoint reported an internal error …` | See midPoint's log. If every call fails, check that `oidc` and `httpBasic` have the same `order`. |
| `midPoint answered HTTP 404 …` | The object doesn't exist, or `MIDPOINT_URL` lacks the context path. |
| `midPoint's response was not what this server expects …` | `MIDPOINT_URL` points to a login page or a proxy, not to midPoint. |
| `Could not reach midPoint …` | Network, DNS or firewall between the server and midPoint. |
| `The TLS connection to midPoint failed …` | Set `MIDPOINT_CA_FILE`. |

## Security checklist

- [ ] Only the HTTPS proxy can reach port 8080, and it routes only the two paths.
- [ ] The client secret is in a Secret or a file only the server's user can read, and only this server uses that client.
- [ ] MCP clients have exact redirect URIs, no wildcards.
- [ ] Only MCP clients get the Audience mapper with `MCP_PUBLIC_URL`.
- [ ] You know which other applications share midPoint's realm: midPoint accepts their tokens too
      ([section 2](#2-midpoint)).
- [ ] Users have only the midPoint authorizations they need. The tools show everything the user may read.
- [ ] Your company allows this data to go to the AI service in use ([section 5](#5-connect-claude)).
- [ ] The audit log is collected, and `io.quarkus.oidc` is not at `DEBUG`.
- [ ] You verified the release, and someone follows new ones.

Report vulnerabilities as described in [SECURITY.md](../SECURITY.md).
