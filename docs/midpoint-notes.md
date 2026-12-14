# midPoint behaviour as observed

What the dev midPoint (`dev/compose.yaml`, seed objects in `dev/midpoint/`) actually did, where the docs are silent or
differ. Provisioning failures (plan 0003) are in the last sections. Observed on 2026-12-10 with images `evolveum/midpoint:4.8-latest` (4.8.15, PostgreSQL 16), `4.10-latest`
(4.10.6) and `4.11-latest` (4.11.1, both PostgreSQL 17). All three behaved the same unless a section says otherwise.
Mock fixtures recorded from these runs: `midpoint-client/src/test/resources/fixtures/<version>/`.

## Containers

- Tags: `<minor>-latest` exists for 4.8, 4.10 and 4.11 and follows the newest patch; patch tags exist too
  (`4.8.15`, `4.10.6`, `4.11.1`). Image label `org.opencontainers.image.version` gives the exact version.
- `MP_SET_midpoint_administrator_initialPassword` sets the administrator password on first start (4.8.1+ otherwise
  generates one).
- 4.8's default password policy allows at most 14 characters. A longer password in a seed object or the variable above
  makes the import fail with "Maximal size (14) was exceeded"; 4.10 and 4.11 accepted 15–16 characters.
- `MP_ENTRY_POINT=<dir>` copies `<dir>/post-initial-objects/*` into midPoint home, which imports them on first start and
  renames them to `*.done`. Files with an `<objects>` root holding several objects work.
- `GET /midpoint/actuator/health` answers `{"status":"UP"}` without authentication. It is UP before seed objects can be
  used, so `dev/wait-for-midpoint.sh` waits for a seeded user's `GET /ws/rest/self` instead. The 4.8 image also has
  a Docker healthcheck.
- With the image already pulled, every version was usable well within the wait script's 600-second default; not timed
  more precisely.

## `GET /ws/rest/self`

- Response: `{"user": {...}}`. `name` and `fullName` are plain JSON strings; `activation.effectiveStatus` is always present,
  `administrativeStatus` only when set explicitly.
- It includes `credentials.password.value.encryptedData` (cipher value) and ignores `exclude` options
  (`exclude=credentials`, `exclude=credentials/password/value`, with or without `options=raw`). The client must drop it.

## `POST /ws/rest/users/search`

- The query language text filter works in the body on all three versions (the 4.8 docs' example link is broken):
  `{"query": {"filter": {"text": "..."}, "paging": {"offset": 0, "maxSize": 3, "orderBy": "name"}}}`.
- Response: `{"object": {"@type": "…#ObjectListType", "object": [...]}}`. A single result is still a list. With no
  results the inner `object` key is missing. No total count.
- Without `orderBy` the order is unstable (it differed between versions), so paging needs `orderBy`. `orderBy: name`
  sorts ignoring case.
- `?exclude=credentials` is honoured here (unlike `/self`).
- midPoint's authorizations limit results: a user whose `#read` authorization covers only `<special>self</special>`
  gets only themself from any search.

## Query language matching

- Plain `contains` is case-sensitive (`name contains "ada"` does not find `ADA.Lovelace`).
- `[polyStringNorm]` on `name` and `fullName` ignores case and diacritics (`"zofie"` and `"žofie"` both find
  `Žofie Nováková`) and drops punctuation and spaces on both sides (`"\"pat\""` and `"o'brien"` find
  `Patrick "Pat" O'Brien`). A term that normalises to nothing (`"%"`, `"  "`) matches every user.
- `[origIgnoreCase]` ignores case but not diacritics. `[stringIgnoreCase]` works for `emailAddress`.
- `%` and `_` are not wildcards: `emailAddress contains[stringIgnoreCase] "%"` and `fullName contains[polyStringNorm] "_"`
  find nothing.
- Escaping: `\"` inside a double-quoted string is a literal quote. The term `x" or name = "administrator`, escaped,
  finds nothing. Prism's grammar has no other escape (see [ADR 0004](adr/0004-query-building.md)).

## Errors

- 401 (wrong password or unknown user): empty body, `WWW-Authenticate: Basic realm="midpoint"`.
- 403: an HTML error page (`text/html`), not an `OperationResult`. `GET /ws/rest/users/{oid}` needs
  `authorization-rest-3#getObject`; without it the answer is 403 even for an OID that doesn't exist.
- 500 on a query syntax error: `OperationResult` JSON with message "Unknown exception occurred" and a Java stack trace
  in `details`. Error bodies are not useful to pass on and may expose internals.

## REST authentication options (for M3)

Checked in each image's `common-security-3.xsd` (inside `BOOT-INF/lib/schema-<version>.jar`).

- All three versions have the flexible-authentication `oidc` module with a `resourceServer` element
  (`OidcResourceServerAuthenticationModuleType`, "since 4.5"). It takes either `jwt` (`jwkSetUri`, symmetric key or
  trusted certificates, `trustedAlgorithm`) or `opaqueToken` (`userInfoUri`), both "since 4.8", each with `realm`,
  `issuerUri` and `nameOfUsernameClaim`.
- 4.8 and 4.10 also accept `realm`, `issuerUri`, `jwkSetUri`, `nameOfUsernameClaim` and the key settings directly on
  `resourceServer`; 4.11 removed those, leaving only `jwt` and `opaqueToken`.

## OIDC bearer tokens on REST (plan 0004)

Observed on 2026-12-11 with the dev Keycloak (`quay.io/keycloak/keycloak:26.8`, 26.8.2, realm `dev/keycloak/`) and
`060-security-policy.xml`, which replaces the default security policy with one whose `rest-default` sequence has an
`oidc` module (`resourceServer/jwt` with `jwkSetUri` and `nameOfUsernameClaim` `preferred_username`) beside `httpBasic`.
Each on 4.8.15, 4.10.6 and 4.11.1 from an empty database, with the same results; all three accept the nested `jwt`
form.

- **Post-initial import overwrites** (`PostInitialDataImport`: `overwrite=true`, `raw=false`), so a seed object with the
  default policy's OID (`…000120`) replaces it. 4.11's default policy adds `credentials/otp` and
  `passwordHintConfigurability`, which 4.8 and 4.10 lack; the seed object leaves both out.
- **Module order matters.** midPoint picks a REST module by the `Authorization` scheme (`Basic`, `Bearer`), but only
  among the modules with the order it is at. With `httpBasic` at order 1 and `oidc` at 2, every bearer request
  failed with 500 and "Couldn't find module with type 'Bearer' in sequence 'rest-default'" in the log. Both at order 1
  works, and Basic keeps working.
- **User mapping:** the `preferred_username` claim is matched against the midPoint user's `name`. A token for a user
  midPoint doesn't have answers 401, empty body, `WWW-Authenticate: Bearer realm="midpoint"` (and the Basic one).
- **No audience check.** midPoint accepts any token the realm signs: the user's token issued for the MCP server, the
  exchanged one (`aud` midPoint), and a token of an unrelated client with no `aud` all logged in as the user.
  `JwtOidcResourceServerConfiguration` builds Spring's decoder with `NimbusJwtDecoder.withJwkSetUri` (or
  `JwtDecoders.fromIssuerLocation` with `issuerUri`) and sets no validator of its own, so Spring's defaults apply:
  signature, `exp` and `nbf` with 60 seconds of clock skew, plus the issuer with `issuerUri` only (read from the
  bytecode, same in 4.8.15, 4.10.6 and 4.11.1; the issuer check was not tried).
- **Bad tokens:** a wrong signature, a malformed token or an expired one gives 401 with `WWW-Authenticate: Bearer …
  error="invalid_token", error_description="An error occurred while attempting to decode the Jwt: …"` (`Invalid
  signature`, `Malformed token`, `Expired JWT`). An expired token still worked for 60 seconds after its `exp`.
- **Issuer and hostname:** Keycloak runs with `KC_HOSTNAME=http://localhost:8180`, so every token says
  `iss` `http://localhost:8180/realms/midpoint`, whether requested from the host or a container;
  `KC_HOSTNAME_BACKCHANNEL_DYNAMIC=true` lets midPoint fetch the keys at `keycloak:8080`. With `jwkSetUri` midPoint
  never reads the issuer, so the two URLs don't clash. `issuerUri` would need one URL that both reach.

Keycloak's standard token exchange, as observed (client `midpoint-mcp`, confidential, "standard token exchange" on):

- The subject token's `aud` must contain the requesting client: an unrelated client's token gives
  `access_denied` "Client is not within the token audience".
- `audience=midpoint` gives a token with `aud` `midpoint`, `azp` `midpoint-mcp`, the same `sub` and
  `preferred_username`, and the subject token's `exp`. Without `audience` the result is the same (it is the only
  audience the client's mappers give). An audience the client has no mapper for gives `invalid_request` "Requested
  audience not available".
- `scope` of the exchanged token drops `openid` (`email profile`).
- The RFC 8707 `resource` parameter in a token request is ignored without an error (no `resource-indicators` feature);
  the audience mappers still set `aud`.

## Seeded provisioning failures (plan 0003)

Observed on 2026-12-10 with 4.8.15, 4.10.6 and 4.11.1 against `osixia/openldap` 2.6.15, each from an empty database
with `dev/seed-failures.sh`. Bundled LDAP connector: 3.7.6 (4.8), 3.9.4 (4.10), 4.0.0 (4.11). Fixtures:
`midpoint-client/src/test/resources/fixtures/<version>/{user,shadow,resource,search}-*.json`, recorded as administrator
with the options `MidpointClient` sends except `exclude` (so they carry the encrypted values a client must drop);
resources without schema, schemaHandling and capabilities.

- **midPoint records a failure only for a change it executes.** A failure in the projector rejects the whole change and
  stores nothing, not even the assignment that was being added: a mapping that throws (REST 400), a resource whose schema
  was never fetched (502 for a role, 250 for a direct construction). The caller sees the error once; nothing later
  shows it. Failures that someone asks about afterwards come from executed changes or from tasks. So "no record" does
  not prove "no failure".
- **What each seeded failure leaves**, the same on all three versions apart from the messages below:

  | Failure | REST answer to the assignment | User | Shadow | Resource |
  |---|---|---|---|---|
  | Duplicate account | 409 | simple record, `fatal_error`; its `operation` names `resourceOid`, `resourceName`, `objectName` (the account DN), no `objectOid` | none linked; the existing entry got a shadow: `exists` true, `live`, no situation, not linked | unchanged (`up`) |
  | Wrong credentials | 204 (kept for retry) | no record (4.8: only `success` records) | linked, `exists` false, `conceived`; pending operation `retry`, `executing`, result `fatal_error`, attempt 1, with the add delta; simple record `in_progress` | `down`, the message names the error |
  | Target down | 204 (kept for retry) | as above | as above | `down`, as above |
  | Broken mapping (recompute task) | (assignment added raw) | complex record, `fatal_error`, `taskRef` and `activityPath`, no `operation` | none | unchanged |

- **Messages** (record `message`; the resource's `operationalState.message` repeats the shadow's after "Status changed
  from UP to DOWN because adding null ended with communication problem, "):
  - Wrong credentials: "Could not create object on the resource: Error communicating with the resource (ldap-badcreds:
    …): Connection failed: …ConnectionFailedException(Unable to bind to LDAP server ldap:3890 as cn=admin,…:
    invalidCredentials:  (49))…".
  - Down: same prefix, then "ConnectionFailedException(Unable to connect to LDAP server ldap:3899:
    ERR_04110_CANNOT_CONNECT_TO_SERVER Cannot connect to the server: Connection refused (connect failed))->…
    ->java.net.ConnectException(Connection refused (connect failed))".
  - Duplicate: "Object already exists on the resource (ldap-main: …): …AlreadyExistsException(Error adding LDAP entry
    uid=ldap.duplicate,…: entryAlreadyExists:  (68))".
  - Broken mapping: 4.8 and 4.10 (Groovy) "Division by zero in (new) expression in mapping in outbound mapping for
    attribute {…}description in role:…(ldap-broken-mapping)"; 4.11 (MEL) "evaluation error at (new) expression in
    mapping in outbound mapping for attribute … :2: / by zero in (new) expression in mapping …".
  - The parenthesis after the resource name differs: 4.8 and 4.10 "ACCOUNT/default (inetOrgPerson), ConnId
    com.evolveum.polygon.connector.ldap.LdapConnector v3.x"; 4.11 "account/default (inetOrgPerson), ConnId LDAP Connector
    v4.0.0".
- **Records per version:** 4.8 also keeps `success` records on users, shadows and resources; 4.10 and 4.11 kept only
  failures in these runs. Tools must filter by status.
- **Shapes per version:** 4.8 uses `metadata`, 4.10+ `@metadata`; a live shadow has no `exists` in 4.8 (absent means
  true) and `exists: true` in 4.10+; 4.10+ shadows add `effectiveOperationPolicy`, `contentDescription`,
  `cachingMetadata`. Single values are JSON objects, several values arrays (`linkRef`, `operationExecution`,
  `pendingOperation`, `operation`).
- **Prefixed keys in search results:** with `options=resolveNames`, 4.10 and 4.11 send the references inside
  `POST /users/search` results as `{"t:oid": …, "t:relation": …, "t:type": …, "targetName": …}`; `GET` of one user
  sends plain `oid`, `relation`, `type`. 4.8 sends plain keys in both.
- **Where secrets appear in responses** (always encrypted, `encryptedData`/`cipherValue`): user
  `credentials/password/value` and `credentials/securityQuestions/questionAnswer/questionAnswer`; shadow
  `credentials/password/value` (cached by 4.10 and 4.11; 4.8 keeps only metadata there);
  `pendingOperation/delta/objectToAdd/credentials/…`; resource
  `connectorConfiguration/configurationProperties/bindPassword`. No cleartext marker appeared in any response.
- **Seeding details:** 4.8's default password policy also rejects passwords that contain the user's names. Creating a
  task with `POST /tasks` answers 202 (the docs say 201). Changing a connector property over REST needs a typed value
  (`xsi:type="xsd:int"` for the port, else 500 "An attempt to modify an immutable").

## Scripts in 4.11

- 4.11's system configuration sets `defaultScriptLanguage` to MEL (`…/expression/language#mel`), and its expression
  profile `configuration`, used by default for objects created by privileged principals (`expressions/defaults`),
  allows only `mel` and `safe-velocity` scripts. A Groovy mapping in such an object fails with "Script interpreter for
  language 'Groovy' is not considered safe; script execution prohibited" (REST 403). 4.8 and 4.10 have neither and run
  scripts as Groovy. The seed's scripts therefore name no language and are valid in both.

## Reading provisioning state over REST

Checked on all three versions as administrator and with the seeded roles.

- **`noFetch`:** `GET /shadows/{oid}?options=noFetch` caused no LDAP search (OpenLDAP log), while a read without it
  searched LDAP twice per read, asking for `userPassword` among others. Without `noFetch` a shadow on the broken
  resources answers 500; with it, 200.
- **`exclude`** is honoured by `GET` by OID (unlike `/self`): `users?exclude=credentials`; `shadows?options=noFetch&
  exclude=credentials&exclude=attributes&exclude=pendingOperation/delta` keeps the pending operations' other fields;
  `resources?options=noFetch&exclude=connectorConfiguration&exclude=schema&exclude=schemaHandling&exclude=capabilities`
  shrinks a resource from about 490 KB to 1.5–2 KB. `include` doesn't limit anything.
- **Queries on users** work as expected: `operationExecution matches (status = "fatal_error" and timestamp > "…")`, and
  dereferencing links, `linkRef/@ matches (operationExecution matches (status = "in_progress"))` or
  `linkRef/@ matches (pendingOperation exists)`. Ordered by `name` they page like M1 searches.
- **4.8 needs `#search` to dereference links.** For a user with only `authorization-model-3#read`, 4.8 answers any
  user search whose filter contains `linkRef/@` with nobody, without an error, even when an `or` branch without it
  matches (`name = "ldap.down" or linkRef/@ matches (…)` found nothing; `name = "ldap.down"` alone found the user).
  Adding `authorization-model-3#search` for `UserType` and `ShadowType` fixes it; either type alone does not
  (each tried on a fresh 4.8.15). Administrators and 4.10, 4.11 with `#read` only are not affected.
- **Queries on shadows** with `noFetch` need the resource and a kind (or object class) in the filter: without the
  resource 500 "Resource not defined in a search query", with only the resource 400 "Object type or object class must
  be specified". `resourceRef matches (oid = "…") and kind = "account" and name = "…"` works; so do `… and kind =
  "account" and pendingOperation exists` and `… and operationExecution matches (status = "in_progress")` (these two
  checked on 4.11 only). `options=raw` searches across resources but needs `authorization-model-3#rawOperation` (403
  for the seeded readers).
- **`options=resolveNames`** adds `targetName` to every reference (`roleMembershipRef`, `assignment/targetRef`,
  construction `resourceRef`, `linkRef` with the shadow's name, a shadow's `resourceRef`) on all three versions. On 4.11
  `mcp.reader`, who may not read roles, still got the role names (not checked on 4.8 and 4.10).
- **Audit:** `GET /ws/rest/audit` answers 400 "Not suitable class found for rest type: audit" on all three versions.
- **Authorizations** (seed roles in `010-roles.xml`): `authorization-rest-3#getObject` for `GET` by OID; model `#read` on
  `ShadowType` and `ResourceType`; on 4.8 also model `#search` on `UserType` and `ShadowType` (above). A shadow read limited by `<owner><special>self</special></owner>` gives the user their
  own shadows and 403 for others. A resource read limited to `<item>` name, operationalState and
  administrativeOperationalState returns only those (plus `oid`, `version`): connector configuration stays unreadable.

