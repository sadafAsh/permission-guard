package permissionguard;

/** Something a {@link ReadOnly} method can read from. */
public enum Source {
    /** Everything. */
    ANY,
    /** Databases, through JDBC. */
    DATABASE,
    /** The file system. */
    FILE,
    /** Directory services such as Active Directory and LDAP, through javax.naming. */
    DIRECTORY,
    /** Outgoing HTTP and socket connections. */
    NETWORK,
    /** Mailboxes, through Jakarta Mail or JavaMail. */
    EMAIL
}
