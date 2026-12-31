package permissionguard;

import java.util.Set;

/** The JDBC and Spring JDBC calls that can write, and the calls that take SQL. */
final class Jdbc {

    private static final Set<String> SQL_OWNERS = Set.of("java/sql/Connection", "java/sql/Statement",
            "java/sql/PreparedStatement", "java/sql/CallableStatement");
    private static final Set<String> SQL_METHODS = Set.of("prepareStatement", "prepareCall", "execute",
            "executeQuery", "executeUpdate", "executeLargeUpdate", "addBatch");
    private static final Set<String> WRITE_METHODS = Set.of("executeUpdate", "executeLargeUpdate",
            "executeBatch", "executeLargeBatch");
    private static final Set<String> RESULT_SET_WRITES = Set.of("insertRow", "updateRow", "deleteRow");

    private static final Set<String> ENTITY_MANAGERS = Set.of("jakarta/persistence/EntityManager",
            "javax/persistence/EntityManager", "org/hibernate/Session", "org/hibernate/StatelessSession",
            "org/hibernate/SharedSessionContract", "org/hibernate/query/QueryProducer");
    private static final Set<String> QUERY_METHODS = Set.of("createQuery", "createNativeQuery",
            "createMutationQuery", "createSelectionQuery", "createNativeMutationQuery", "createSQLQuery");
    private static final Set<String> SPRING = Set.of("org/springframework/jdbc/core/JdbcTemplate",
            "org/springframework/jdbc/core/JdbcOperations",
            "org/springframework/jdbc/core/namedparam/NamedParameterJdbcTemplate",
            "org/springframework/jdbc/core/namedparam/NamedParameterJdbcOperations",
            "org/springframework/jdbc/core/simple/JdbcClient");
    private static final Set<String> SPRING_WRITE_METHODS = Set.of("update", "batchUpdate");
    private static final String SPRING_CLIENT_STATEMENT = "org/springframework/jdbc/core/simple/JdbcClient$StatementSpec";
    private static final Set<String> SPRING_INSERTS = Set.of("org/springframework/jdbc/core/simple/SimpleJdbcInsert",
            "org/springframework/jdbc/core/simple/SimpleJdbcInsertOperations");

    private Jdbc() {
    }

    /** Whether the call is a write whatever SQL it runs. */
    static boolean alwaysWrites(String owner, String name) {
        return SQL_OWNERS.contains(owner) && WRITE_METHODS.contains(name)
                || owner.equals("java/sql/ResultSet") && RESULT_SET_WRITES.contains(name)
                || SPRING.contains(owner) && SPRING_WRITE_METHODS.contains(name)
                || owner.equals(SPRING_CLIENT_STATEMENT) && name.equals("update")
                || SPRING_INSERTS.contains(owner) && name.startsWith("execute");
    }

    /** Whether the call is one of JDBC itself, which is what a library's writes end up in. */
    static boolean isJdbc(String owner) {
        return SQL_OWNERS.contains(owner) || owner.equals("java/sql/ResultSet");
    }

    /**
     * Whether the call gets a connection, whatever the type of the data source. A pool that finds only
     * at the socket that it is blocked takes its connections for broken, so this is checked before.
     */
    static boolean connects(String name, String descriptor) {
        return name.equals("getConnection") && descriptor.endsWith(")Ljava/sql/Connection;");
    }

    /** Whether the call takes SQL text as its first argument, and only writes if that SQL does. */
    static boolean takesSql(String owner, String name, String descriptor) {
        return (SQL_OWNERS.contains(owner) && SQL_METHODS.contains(name)
                || SPRING.contains(owner) && (name.startsWith("query") || name.equals("execute") || name.equals("sql")))
                && descriptor.startsWith("(Ljava/lang/String;");
    }

    /** Whether the call takes SQL, HQL or JPQL, in JDBC, JPA, Hibernate or Spring JDBC. */
    static boolean runsSql(String owner, String name, String descriptor) {
        return takesSql(owner, name, descriptor)
                || ENTITY_MANAGERS.contains(owner) && QUERY_METHODS.contains(name)
                        && descriptor.startsWith("(Ljava/lang/String;")
                || SPRING.contains(owner) && SPRING_WRITE_METHODS.contains(name)
                        && (descriptor.startsWith("(Ljava/lang/String;") || descriptor.startsWith("([Ljava/lang/String;"));
    }
}
