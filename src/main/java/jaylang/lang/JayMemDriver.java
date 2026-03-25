/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.lang;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.DriverPropertyInfo;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class JayMemDriver implements Driver {
    private static final String URL_PREFIX = "jdbc:jaymem:";
    private static final AtomicBoolean REGISTERED = new AtomicBoolean();
    private static final Map<String, Database> DATABASES = new ConcurrentHashMap<>();
    private static final Pattern CREATE_TABLE = Pattern.compile("(?is)^create\\s+table\\s+([a-zA-Z_][\\w]*)\\s*\\((.*)\\)$");
    private static final Pattern INSERT_VALUES = Pattern.compile("(?is)^insert\\s+into\\s+([a-zA-Z_][\\w]*)\\s+values\\s*\\((.*)\\)$");
    private static final Pattern SELECT = Pattern.compile("(?is)^select\\s+(.*?)\\s+from\\s+([a-zA-Z_][\\w]*)(?:\\s+order\\s+by\\s+([a-zA-Z_][\\w]*))?$");

    static {
        ensureRegistered();
    }

    public static void ensureRegistered() {
        if (REGISTERED.compareAndSet(false, true)) {
            try {
                DriverManager.registerDriver(new JayMemDriver());
            } catch (SQLException ex) {
                throw new IllegalStateException("Could not register JayMemDriver", ex);
            }
        }
    }

    @Override
    public Connection connect(String url, Properties info) throws SQLException {
        if (!acceptsURL(url)) {
            return null;
        }
        String name = url.substring(URL_PREFIX.length()).trim();
        if (name.isEmpty()) {
            name = "default";
        }
        Database database = DATABASES.computeIfAbsent(name, ignored -> new Database());
        return newConnection(database, url);
    }

    @Override
    public boolean acceptsURL(String url) {
        return url != null && url.startsWith(URL_PREFIX);
    }

    @Override
    public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
        return new DriverPropertyInfo[0];
    }

    @Override
    public int getMajorVersion() {
        return 1;
    }

    @Override
    public int getMinorVersion() {
        return 0;
    }

    @Override
    public boolean jdbcCompliant() {
        return false;
    }

    @Override
    public Logger getParentLogger() {
        return Logger.getLogger("jaylang.lang");
    }

    private static Connection newConnection(Database database, String url) {
        ConnectionState state = new ConnectionState(database, url);
        return (Connection) Proxy.newProxyInstance(
                JayMemDriver.class.getClassLoader(),
                new Class[]{Connection.class},
                new ConnectionHandler(state)
        );
    }

    private static final class ConnectionState {
        private final Database database;
        private final String url;
        private boolean closed;

        private ConnectionState(Database database, String url) {
            this.database = database;
            this.url = url;
        }
    }

    private static class StatementState {
        private final Database database;
        private QueryResult lastResult;
        private int updateCount = -1;
        private boolean closed;

        private StatementState(Database database) {
            this.database = database;
        }
    }

    private static final class PreparedStatementState extends StatementState {
        private final String template;
        private final Map<Integer, Object> parameters = new LinkedHashMap<>();

        private PreparedStatementState(Database database, String template) {
            super(database);
            this.template = template;
        }
    }

    private static final class ResultSetState {
        private final QueryResult result;
        private int index = -1;
        private boolean closed;

        private ResultSetState(QueryResult result) {
            this.result = result;
        }
    }

    private static final class ConnectionHandler implements InvocationHandler {
        private final ConnectionState state;

        private ConnectionHandler(ConnectionState state) {
            this.state = state;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            return switch (name) {
                case "createStatement" -> ensureOpen(newStatement(state.database));
                case "prepareStatement" -> ensureOpen(newPreparedStatement(state.database, (String) args[0]));
                case "close" -> {
                    state.closed = true;
                    yield null;
                }
                case "isClosed" -> state.closed;
                case "getAutoCommit" -> true;
                case "setAutoCommit", "commit", "rollback", "clearWarnings", "setReadOnly", "setCatalog", "setSchema", "abort", "setNetworkTimeout" -> null;
                case "getWarnings" -> null;
                case "isReadOnly" -> false;
                case "isValid" -> !state.closed;
                case "getCatalog", "getSchema" -> null;
                case "getTransactionIsolation" -> Connection.TRANSACTION_NONE;
                case "getMetaData" -> newDatabaseMetaData(state.url);
                case "unwrap" -> unwrap(proxy, method, args);
                case "isWrapperFor" -> isWrapperFor(method, args, Connection.class);
                case "toString" -> "JayMemConnection[" + state.url + "]";
                default -> defaultValueOrUnsupported(method);
            };
        }

        private Object ensureOpen(Object value) throws SQLException {
            if (state.closed) {
                throw new SQLException("Connection is closed");
            }
            return value;
        }
    }

    private static class StatementHandler implements InvocationHandler {
        protected final StatementState state;

        private StatementHandler(StatementState state) {
            this.state = state;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            return switch (name) {
                case "execute" -> execute((String) args[0]);
                case "executeQuery" -> query((String) args[0]);
                case "executeUpdate" -> update((String) args[0]);
                case "getResultSet" -> state.lastResult == null ? null : newResultSet(state.lastResult);
                case "getUpdateCount" -> state.updateCount;
                case "close" -> {
                    state.closed = true;
                    yield null;
                }
                case "isClosed" -> state.closed;
                case "clearWarnings", "closeOnCompletion", "cancel", "clearBatch", "addBatch" -> null;
                case "getWarnings" -> null;
                case "isCloseOnCompletion" -> false;
                case "getConnection" -> newConnection(state.database, URL_PREFIX + "statement");
                case "unwrap" -> unwrap(proxy, method, args);
                case "isWrapperFor" -> isWrapperFor(method, args, Statement.class);
                case "toString" -> "JayMemStatement";
                default -> defaultValueOrUnsupported(method);
            };
        }

        protected boolean execute(String sql) throws SQLException {
            ensureOpen();
            String normalized = normalizeSql(sql);
            if (looksLikeSelect(normalized)) {
                state.lastResult = executeQuery(state.database, normalized);
                state.updateCount = -1;
                return true;
            }
            state.lastResult = null;
            state.updateCount = executeUpdate(state.database, normalized);
            return false;
        }

        protected ResultSet query(String sql) throws SQLException {
            ensureOpen();
            state.lastResult = executeQuery(state.database, normalizeSql(sql));
            state.updateCount = -1;
            return newResultSet(state.lastResult);
        }

        protected int update(String sql) throws SQLException {
            ensureOpen();
            state.lastResult = null;
            state.updateCount = executeUpdate(state.database, normalizeSql(sql));
            return state.updateCount;
        }

        protected void ensureOpen() throws SQLException {
            if (state.closed) {
                throw new SQLException("Statement is closed");
            }
        }
    }

    private static final class PreparedStatementHandler extends StatementHandler {
        private final PreparedStatementState preparedState;

        private PreparedStatementHandler(PreparedStatementState state) {
            super(state);
            this.preparedState = state;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            return switch (name) {
                case "setString", "setNString", "setObject" -> {
                    preparedState.parameters.put((Integer) args[0], args[1]);
                    yield null;
                }
                case "setInt", "setLong", "setDouble", "setFloat", "setBoolean" -> {
                    preparedState.parameters.put((Integer) args[0], args[1]);
                    yield null;
                }
                case "clearParameters" -> {
                    preparedState.parameters.clear();
                    yield null;
                }
                case "execute" -> execute(bindSql(preparedState.template, preparedState.parameters));
                case "executeQuery" -> query(bindSql(preparedState.template, preparedState.parameters));
                case "executeUpdate" -> update(bindSql(preparedState.template, preparedState.parameters));
                case "isWrapperFor" -> isWrapperFor(method, args, PreparedStatement.class);
                case "unwrap" -> unwrap(proxy, method, args);
                case "toString" -> "JayMemPreparedStatement[" + preparedState.template + "]";
                default -> super.invoke(proxy, method, args);
            };
        }
    }

    private static final class ResultSetHandler implements InvocationHandler {
        private final ResultSetState state;

        private ResultSetHandler(ResultSetState state) {
            this.state = state;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            return switch (name) {
                case "next" -> next();
                case "getString" -> Objects.toString(value(args[0]), null);
                case "getInt" -> asNumber(value(args[0])).intValue();
                case "getLong" -> asNumber(value(args[0])).longValue();
                case "getDouble" -> asNumber(value(args[0])).doubleValue();
                case "getBoolean" -> asBoolean(value(args[0]));
                case "getObject" -> value(args[0]);
                case "findColumn" -> state.result.indexOfColumn((String) args[0]) + 1;
                case "getMetaData" -> newResultSetMetaData(state.result);
                case "close" -> {
                    state.closed = true;
                    yield null;
                }
                case "isClosed" -> state.closed;
                case "wasNull" -> false;
                case "unwrap" -> unwrap(proxy, method, args);
                case "isWrapperFor" -> isWrapperFor(method, args, ResultSet.class);
                case "toString" -> "JayMemResultSet";
                default -> defaultValueOrUnsupported(method);
            };
        }

        private boolean next() throws SQLException {
            ensureOpen();
            if (state.index + 1 < state.result.rows().size()) {
                state.index++;
                return true;
            }
            state.index = state.result.rows().size();
            return false;
        }

        private Object value(Object selector) throws SQLException {
            ensureOpen();
            if (state.index < 0 || state.index >= state.result.rows().size()) {
                throw new SQLException("Cursor is not positioned on a row");
            }
            int columnIndex;
            if (selector instanceof Integer index) {
                columnIndex = index - 1;
            } else {
                columnIndex = state.result.indexOfColumn(String.valueOf(selector));
            }
            if (columnIndex < 0 || columnIndex >= state.result.columns().size()) {
                throw new SQLException("Column not found: " + selector);
            }
            return state.result.rows().get(state.index).get(columnIndex);
        }

        private void ensureOpen() throws SQLException {
            if (state.closed) {
                throw new SQLException("ResultSet is closed");
            }
        }
    }

    private record QueryResult(List<String> columns, List<List<Object>> rows) {
        private int indexOfColumn(String name) {
            for (int i = 0; i < columns.size(); i++) {
                if (columns.get(i).equalsIgnoreCase(name)) {
                    return i;
                }
            }
            return -1;
        }
    }

    private static final class Database {
        private final Map<String, Table> tables = new LinkedHashMap<>();
    }

    private static final class Table {
        private final String name;
        private final List<String> columns;
        private final Map<String, Integer> indexByName;
        private final List<List<Object>> rows = new ArrayList<>();

        private Table(String name, List<String> columns) {
            this.name = name;
            this.columns = List.copyOf(columns);
            this.indexByName = new LinkedHashMap<>();
            for (int i = 0; i < columns.size(); i++) {
                this.indexByName.put(columns.get(i).toLowerCase(Locale.ROOT), i);
            }
        }

        private int indexOf(String column) throws SQLException {
            Integer index = indexByName.get(column.toLowerCase(Locale.ROOT));
            if (index == null) {
                throw new SQLException("Unknown column " + column + " in table " + name);
            }
            return index;
        }
    }

    private static Statement newStatement(Database database) {
        StatementState state = new StatementState(database);
        return (Statement) Proxy.newProxyInstance(
                JayMemDriver.class.getClassLoader(),
                new Class[]{Statement.class},
                new StatementHandler(state)
        );
    }

    private static PreparedStatement newPreparedStatement(Database database, String sql) {
        PreparedStatementState state = new PreparedStatementState(database, sql);
        return (PreparedStatement) Proxy.newProxyInstance(
                JayMemDriver.class.getClassLoader(),
                new Class[]{PreparedStatement.class},
                new PreparedStatementHandler(state)
        );
    }

    private static ResultSet newResultSet(QueryResult result) {
        ResultSetState state = new ResultSetState(result);
        return (ResultSet) Proxy.newProxyInstance(
                JayMemDriver.class.getClassLoader(),
                new Class[]{ResultSet.class},
                new ResultSetHandler(state)
        );
    }

    private static DatabaseMetaData newDatabaseMetaData(String url) {
        InvocationHandler handler = (proxy, method, args) -> switch (method.getName()) {
            case "getURL" -> url;
            case "getDriverName" -> "JayMemDriver";
            case "getDriverVersion" -> "1.0";
            case "getDatabaseProductName" -> "JayMem";
            case "getDatabaseProductVersion" -> "1.0";
            case "unwrap" -> unwrap(proxy, method, args);
            case "isWrapperFor" -> isWrapperFor(method, args, DatabaseMetaData.class);
            default -> defaultValueOrUnsupported(method);
        };
        return (DatabaseMetaData) Proxy.newProxyInstance(
                JayMemDriver.class.getClassLoader(),
                new Class[]{DatabaseMetaData.class},
                handler
        );
    }

    private static ResultSetMetaData newResultSetMetaData(QueryResult result) {
        InvocationHandler handler = (proxy, method, args) -> switch (method.getName()) {
            case "getColumnCount" -> result.columns().size();
            case "getColumnLabel", "getColumnName" -> result.columns().get((Integer) args[0] - 1);
            case "getColumnType" -> Types.VARCHAR;
            case "getColumnTypeName" -> "VARCHAR";
            case "getColumnClassName" -> String.class.getName();
            case "unwrap" -> unwrap(proxy, method, args);
            case "isWrapperFor" -> isWrapperFor(method, args, ResultSetMetaData.class);
            default -> defaultValueOrUnsupported(method);
        };
        return (ResultSetMetaData) Proxy.newProxyInstance(
                JayMemDriver.class.getClassLoader(),
                new Class[]{ResultSetMetaData.class},
                handler
        );
    }

    private static QueryResult executeQuery(Database database, String sql) throws SQLException {
        Matcher matcher = SELECT.matcher(sql);
        if (!matcher.matches()) {
            throw new SQLException("Unsupported select statement: " + sql);
        }
        String columnSpec = matcher.group(1).trim();
        String tableName = matcher.group(2).trim();
        String orderBy = matcher.group(3) == null ? null : matcher.group(3).trim();
        Table table = requireTable(database, tableName);
        List<String> selectedColumns;
        if (columnSpec.equals("*")) {
            selectedColumns = table.columns;
        } else {
            selectedColumns = new ArrayList<>();
            for (String column : splitCsv(columnSpec)) {
                selectedColumns.add(column.trim());
            }
        }

        List<List<Object>> rows = new ArrayList<>();
        for (List<Object> row : table.rows) {
            List<Object> values = new ArrayList<>(selectedColumns.size());
            for (String column : selectedColumns) {
                values.add(row.get(table.indexOf(column)));
            }
            rows.add(values);
        }
        if (orderBy != null && !orderBy.isBlank()) {
            int orderIndex = table.indexOf(orderBy);
            List<RowWithKey> sortable = new ArrayList<>(table.rows.size());
            for (List<Object> row : table.rows) {
                List<Object> projection = new ArrayList<>(selectedColumns.size());
                for (String column : selectedColumns) {
                    projection.add(row.get(table.indexOf(column)));
                }
                sortable.add(new RowWithKey(row.get(orderIndex), projection));
            }
            sortable.sort(Comparator.comparing(RowWithKey::key, JayMemDriver::compareValues));
            rows = new ArrayList<>(sortable.size());
            for (RowWithKey entry : sortable) {
                rows.add(entry.values());
            }
        }
        return new QueryResult(List.copyOf(selectedColumns), rows);
    }

    private record RowWithKey(Object key, List<Object> values) {
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static int compareValues(Object left, Object right) {
        if (left == right) {
            return 0;
        }
        if (left == null) {
            return -1;
        }
        if (right == null) {
            return 1;
        }
        if (left instanceof Comparable comparable && right.getClass().isAssignableFrom(left.getClass())) {
            return comparable.compareTo(right);
        }
        return String.valueOf(left).compareTo(String.valueOf(right));
    }

    private static int executeUpdate(Database database, String sql) throws SQLException {
        Matcher createMatcher = CREATE_TABLE.matcher(sql);
        if (createMatcher.matches()) {
            String tableName = createMatcher.group(1).trim();
            String columnSpec = createMatcher.group(2).trim();
            List<String> columns = new ArrayList<>();
            for (String column : splitCsv(columnSpec)) {
                String[] parts = column.trim().split("\\s+");
                if (parts.length == 0 || parts[0].isBlank()) {
                    continue;
                }
                columns.add(parts[0].trim());
            }
            if (columns.isEmpty()) {
                throw new SQLException("No columns defined in CREATE TABLE");
            }
            database.tables.put(tableName.toLowerCase(Locale.ROOT), new Table(tableName, columns));
            return 0;
        }

        Matcher insertMatcher = INSERT_VALUES.matcher(sql);
        if (insertMatcher.matches()) {
            String tableName = insertMatcher.group(1).trim();
            String valuesSpec = insertMatcher.group(2).trim();
            Table table = requireTable(database, tableName);
            List<String> tokens = splitCsv(valuesSpec);
            if (tokens.size() != table.columns.size()) {
                throw new SQLException("Expected " + table.columns.size() + " values for table " + table.name + " but got " + tokens.size());
            }
            List<Object> row = new ArrayList<>(tokens.size());
            for (String token : tokens) {
                row.add(parseLiteral(token.trim()));
            }
            table.rows.add(row);
            return 1;
        }

        throw new SQLException("Unsupported statement: " + sql);
    }

    private static Table requireTable(Database database, String tableName) throws SQLException {
        Table table = database.tables.get(tableName.toLowerCase(Locale.ROOT));
        if (table == null) {
            throw new SQLException("Unknown table: " + tableName);
        }
        return table;
    }

    private static boolean looksLikeSelect(String sql) {
        return sql.trim().toLowerCase(Locale.ROOT).startsWith("select ");
    }

    private static String normalizeSql(String sql) {
        if (sql == null) {
            return "";
        }
        String value = sql.trim();
        while (value.endsWith(";")) {
            value = value.substring(0, value.length() - 1).trim();
        }
        return value;
    }

    private static List<String> splitCsv(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        List<String> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inSingleQuotes = false;
        boolean inDoubleQuotes = false;
        int depth = 0;
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch == '\'' && !inDoubleQuotes) {
                inSingleQuotes = !inSingleQuotes;
                current.append(ch);
                continue;
            }
            if (ch == '"' && !inSingleQuotes) {
                inDoubleQuotes = !inDoubleQuotes;
                current.append(ch);
                continue;
            }
            if (!inSingleQuotes && !inDoubleQuotes) {
                if (ch == '(') {
                    depth++;
                } else if (ch == ')') {
                    depth = Math.max(0, depth - 1);
                } else if (ch == ',' && depth == 0) {
                    tokens.add(current.toString().trim());
                    current.setLength(0);
                    continue;
                }
            }
            current.append(ch);
        }
        if (current.length() > 0) {
            tokens.add(current.toString().trim());
        }
        return tokens;
    }

    private static Object parseLiteral(String token) {
        String value = token.trim();
        if (value.equalsIgnoreCase("null")) {
            return null;
        }
        if (value.equalsIgnoreCase("true") || value.equalsIgnoreCase("false")) {
            return Boolean.parseBoolean(value);
        }
        if ((value.startsWith("'") && value.endsWith("'")) || (value.startsWith("\"") && value.endsWith("\""))) {
            String inner = value.substring(1, value.length() - 1);
            return inner.replace("''", "'").replace("\\\"", "\"");
        }
        if (value.matches("-?\\d+")) {
            try {
                return Integer.parseInt(value);
            } catch (NumberFormatException ignored) {
                return Long.parseLong(value);
            }
        }
        if (value.matches("-?\\d+\\.\\d+")) {
            return Double.parseDouble(value);
        }
        return value;
    }

    private static String bindSql(String template, Map<Integer, Object> parameters) {
        StringBuilder builder = new StringBuilder();
        int parameterIndex = 1;
        for (int i = 0; i < template.length(); i++) {
            char ch = template.charAt(i);
            if (ch == '?') {
                builder.append(renderLiteral(parameters.get(parameterIndex++)));
            } else {
                builder.append(ch);
            }
        }
        return builder.toString();
    }

    private static String renderLiteral(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof Number || value instanceof Boolean) {
            return value.toString();
        }
        return '\'' + value.toString().replace("'", "''") + '\'';
    }

    private static Object defaultValueOrUnsupported(Method method) throws SQLException {
        Class<?> returnType = method.getReturnType();
        if (returnType == void.class) {
            return null;
        }
        if (returnType == boolean.class) {
            return false;
        }
        if (returnType == byte.class) {
            return (byte) 0;
        }
        if (returnType == short.class) {
            return (short) 0;
        }
        if (returnType == int.class) {
            return 0;
        }
        if (returnType == long.class) {
            return 0L;
        }
        if (returnType == float.class) {
            return 0f;
        }
        if (returnType == double.class) {
            return 0d;
        }
        if (returnType == char.class) {
            return '\0';
        }
        if (returnType == String.class) {
            return null;
        }
        throw new SQLFeatureNotSupportedException("Method not supported: " + method.getName());
    }

    private static Object unwrap(Object proxy, Method method, Object[] args) throws SQLException {
        Class<?> requested = (Class<?>) args[0];
        if (requested.isInstance(proxy)) {
            return proxy;
        }
        throw new SQLException("Not a wrapper for " + requested.getName());
    }

    private static boolean isWrapperFor(Method method, Object[] args, Class<?> type) {
        Class<?> requested = (Class<?>) args[0];
        return requested.isAssignableFrom(type);
    }

    private static Number asNumber(Object value) {
        if (value instanceof Number number) {
            return number;
        }
        if (value == null) {
            return 0;
        }
        try {
            return Double.parseDouble(String.valueOf(value));
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    private static boolean asBoolean(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        return Boolean.parseBoolean(String.valueOf(value));
    }
}
