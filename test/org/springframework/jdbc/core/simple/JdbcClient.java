package org.springframework.jdbc.core.simple;

/** Stands for Spring's interface of the same name. */
public interface JdbcClient {

    StatementSpec sql(String sql);

    interface StatementSpec {

        int update();
    }
}
