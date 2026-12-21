package dev.sqlpilot.db;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

/** Fabrique de connexions JDBC (PostgreSQL en production, Derby embarqué dans les tests). */
public interface Database {
    Connection open() throws SQLException;

    static Database jdbc(String url, String user, String password) {
        return () -> DriverManager.getConnection(url, user == null || user.isEmpty() ? null : user,
                password == null || password.isEmpty() ? null : password);
    }
}
