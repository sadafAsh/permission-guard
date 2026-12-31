package fixture.sql.safe;

import permissionguard.DynamicSql;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** SQL that no user can influence, built in the usual ways. None of it may be reported. */
public class Safe {

    enum Column {
        NAME("name"), CREATED("created_at");

        final String sql;

        Column(String sql) {
            this.sql = sql;
        }
    }

    interface Table {
        String name();
    }

    static final class Users implements Table {
        @Override
        public String name() {
            return "users";
        }
    }

    private static final String COLUMNS = "id, name";
    private static final String JOINED = String.join(", ", List.of("id", "name"));
    private static final Map<String, String> SORT = Map.of("name", "name", "date", "created_at");
    private final Connection connection;
    private final String select;

    Safe(Connection connection) {
        this(connection, "SELECT * FROM t");
    }

    private Safe(Connection connection, String select) {
        this.connection = connection;
        this.select = select;
    }

    public void constants(String name) throws SQLException {
        try (PreparedStatement s = connection.prepareStatement("SELECT " + COLUMNS + " FROM t WHERE name = ?")) {
            s.setString(1, name);
            s.executeQuery();
        }
    }

    public void fields() throws SQLException {
        connection.prepareStatement(select + " WHERE " + JOINED + " IS NOT NULL");
    }

    public void harmlessTypes(int limit, long id, LocalDate date, Integer boxed, boolean all) throws SQLException {
        connection.prepareStatement("SELECT * FROM t WHERE id = " + id + " AND d = '" + date + "' LIMIT " + limit
                + " OFFSET " + boxed + all + Integer.parseInt("1"));
    }

    public void enums(Column column) throws SQLException {
        connection.prepareStatement("SELECT * FROM t ORDER BY " + column.sql + column + column.name());
    }

    public void chosen(String sort, boolean descending) throws SQLException {
        String column = switch (sort) {
            case "name" -> "name";
            case "date" -> "created_at";
            default -> throw new IllegalArgumentException(sort);
        };
        connection.prepareStatement("SELECT * FROM t ORDER BY " + column + (descending ? " DESC" : ""));
    }

    public void lookedUp(String sort) throws SQLException {
        connection.prepareStatement("SELECT * FROM t ORDER BY " + SORT.get(sort));
        connection.prepareStatement("SELECT * FROM t ORDER BY " + SORT.getOrDefault(sort, "id"));
    }

    public List<String> filters(String name, String email) throws SQLException {
        StringBuilder sql = new StringBuilder("SELECT * FROM t WHERE 1 = 1");
        List<String> values = new ArrayList<>();
        if (name != null) {
            sql.append(" AND name = ?");
            values.add(name);
        }
        addEmail(sql, values, email);
        for (int i = 0; i < values.size(); i++) {
            sql.append(i).append(',');
        }
        connection.prepareStatement(sql.toString());
        return values;
    }

    private static void addEmail(StringBuilder sql, List<String> values, String email) {
        sql.append(" AND email = ?");
        values.add(email);
    }

    public void collections(List<String> ids) throws SQLException {
        List<String> conditions = new ArrayList<>();
        conditions.add("a = ?");
        conditions.add("b = ?");
        connection.prepareStatement("SELECT * FROM t WHERE " + String.join(" AND ", conditions));
        connection.prepareStatement("SELECT * FROM t WHERE id IN (" + ids.stream().map(id -> "?")
                .collect(Collectors.joining(", ")) + ")");
        connection.prepareStatement("SELECT " + conditions.stream().map(c -> "coalesce(" + c + ")")
                .collect(Collectors.joining(", ")));
    }

    public void formatted(long id) throws SQLException {
        connection.prepareStatement(String.format("SELECT * FROM %s WHERE id = %d", "t", id));
        connection.prepareStatement("SELECT * FROM %s".formatted(new Users().name()));
    }

    public void throughInterface(Table table) throws SQLException {
        connection.prepareStatement("SELECT * FROM " + table.name());
    }

    public void lambdas(long id) throws SQLException {
        Function<Long, String> build = value -> "SELECT * FROM t WHERE id = " + value;
        connection.prepareStatement(build.apply(id));
    }

    /** One unsafe use of a helper must not taint its other uses. */
    public void helper(String text) throws SQLException {
        connection.prepareStatement("SELECT * FROM " + quoted("t"));
        connection.prepareStatement("SELECT * FROM " + quoted(quoted("t")));
        StringBuilder sql = new StringBuilder("SELECT ");
        addQuoted(sql, "id");
        connection.prepareStatement(sql.toString());
        StringBuilder message = new StringBuilder();
        addQuoted(message, text);
        System.out.println(quoted(text) + message);
    }

    private static String quoted(String text) {
        return "\"" + text.strip() + "\"";
    }

    private static void addQuoted(StringBuilder target, String text) {
        target.append(quoted(text));
    }

    @DynamicSql("the caller is an administrator's tool")
    public ResultSet accepted(String sql) throws SQLException {
        Function<String, String> trim = text -> {
            try {
                connection.prepareStatement(text + sql);
                return sql;
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        };
        trim.apply(sql);
        return run(sql + " LIMIT 1");
    }

    public void shared() throws SQLException {
        run("SELECT 1");
        for (String table : new String[] {"a", "b"}) {
            run("SELECT count(*) FROM " + table);
        }
    }

    private ResultSet run(String sql) throws SQLException {
        try (var statement = connection.createStatement()) {
            return statement.executeQuery(sql);
        }
    }
}
