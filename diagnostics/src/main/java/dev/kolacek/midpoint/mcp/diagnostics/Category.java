package dev.kolacek.midpoint.mcp.diagnostics;

/** The cause a rule recognised in midPoint's evidence. {@link #UNKNOWN} when no rule matched: never a guess. */
public enum Category {
    /** midPoint could not connect to the target system. */
    TARGET_UNREACHABLE,
    /** The target system rejected the credentials midPoint uses for it. */
    CREDENTIALS_REJECTED,
    /** The target system already has an account with the identifier midPoint tried to create. */
    ACCOUNT_ALREADY_EXISTS,
    /** An expression in a mapping failed, so midPoint could not compute what to provision. */
    MAPPING_ERROR,
    /** No rule matched the evidence. */
    UNKNOWN
}
