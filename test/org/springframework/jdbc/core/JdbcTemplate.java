package org.springframework.jdbc.core;

import java.util.List;
import java.util.Map;

/** Stands for Spring's class of the same name: the same methods, which count the calls that reach them. */
public class JdbcTemplate {

    public int calls;

    public void execute(String sql) {
        calls++;
    }

    public List<Map<String, Object>> queryForList(String sql, Object... arguments) {
        calls++;
        return List.of();
    }

    public int update(String sql, Object... arguments) {
        return ++calls;
    }

    public int[] batchUpdate(String... sql) {
        calls++;
        return new int[0];
    }
}
