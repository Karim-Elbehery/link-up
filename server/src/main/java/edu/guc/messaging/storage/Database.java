package edu.guc.messaging.storage;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Opens the SQLite file and creates tables from schema.sql.
 * Shared by UserRepository (Member A) and MessageRepository (Member B).
 * NOTE: one shared connection -> repositories should synchronize on it (or use a pool later).
 */
public final class Database implements AutoCloseable {

    private final Connection connection;

    public Database(String path) throws SQLException, IOException {
        this.connection = DriverManager.getConnection("jdbc:sqlite:" + path);
        initSchema();
    }

    public Connection connection() {
        return connection;
    }

    private void initSchema() throws SQLException, IOException {
        try (
            InputStream in = Database.class.getResourceAsStream("/schema.sql")
        ) {
            if (in == null) throw new IOException(
                "schema.sql not found on classpath"
            );
            String sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            try (Statement st = connection.createStatement()) {
                for (String statement : sql.split(";")) {
                    if (!statement.isBlank()) st.execute(statement);
                }
            }
        }
    }

    @Override
    public void close() {
        try {
            connection.close();
        } catch (SQLException ignored) {}
    }
}
