/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.lang;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class JayDb {
    static {
        JayMemDriver.ensureRegistered();
    }

    private JayDb() {
    }

    public static Connection connect(String url) {
        try {
            return DriverManager.getConnection(url);
        } catch (SQLException ex) {
            throw new IllegalStateException("Database connection failed for " + url + ": " + ex.getMessage(), ex);
        }
    }

    public static Connection connect(String url, String user, String password) {
        try {
            return DriverManager.getConnection(url, user, password);
        } catch (SQLException ex) {
            throw new IllegalStateException("Database connection failed for " + url + ": " + ex.getMessage(), ex);
        }
    }

    public static void exec(Connection connection, String sql) {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        } catch (SQLException ex) {
            throw new IllegalStateException("Database statement failed: " + ex.getMessage(), ex);
        }
    }

    public static List<String> queryStrings(Connection connection, String sql) {
        List<String> values = new ArrayList<>();
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(sql)) {
            while (resultSet.next()) {
                values.add(resultSet.getString(1));
            }
            return values;
        } catch (SQLException ex) {
            throw new IllegalStateException("Database query failed: " + ex.getMessage(), ex);
        }
    }

    public static List<Map<String, Object>> queryRows(Connection connection, String sql) {
        List<Map<String, Object>> rows = new ArrayList<>();
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(sql)) {
            int columnCount = resultSet.getMetaData().getColumnCount();
            while (resultSet.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (int column = 1; column <= columnCount; column++) {
                    row.put(resultSet.getMetaData().getColumnLabel(column), resultSet.getObject(column));
                }
                rows.add(row);
            }
            return rows;
        } catch (SQLException ex) {
            throw new IllegalStateException("Database query failed: " + ex.getMessage(), ex);
        }
    }
}
