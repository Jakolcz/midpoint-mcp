package dev.kolacek.midpoint.mcp.client;

/**
 * A reference from one midPoint object to another. Values are midPoint text and therefore untrusted; any but {@code
 * oid} may be {@code null}.
 *
 * @param type the target's type without namespace prefix, e.g. {@code RoleType}, {@code ResourceType}
 * @param relation the relation without namespace prefix, e.g. {@code default}, {@code manager}
 * @param name the target's name as midPoint resolved it ({@code targetName})
 */
public record ObjectRef(String oid, String type, String relation, String name) {}
