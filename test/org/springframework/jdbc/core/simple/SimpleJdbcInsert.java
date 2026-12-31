package org.springframework.jdbc.core.simple;

import java.util.Map;

/** Stands for Spring's class of the same name. */
public class SimpleJdbcInsert {

    public int calls;

    public int execute(Map<String, ?> values) {
        return ++calls;
    }
}
