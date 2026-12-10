package edu.guc.messaging.storage;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;

/** Users and login-token tables. OWNER: Member A. */
public final class UserRepository {

    private final Database db;

    public UserRepository(Database db) {
        this.db = db;
    }

    /** Inserts a new user. @throws DuplicateUserException if the username already exists. */
    public void create(String username, String passwordHash) {
        String sql =
            "INSERT INTO users (username, password_hash, created_at) VALUES (?, ?, ?)";
        long now = System.currentTimeMillis();
        Connection conn = db.connection();
        try {
            synchronized (conn) {
                try (PreparedStatement ps = conn.prepareStatement(sql)) {
                    ps.setString(1, username);
                    ps.setString(2, passwordHash);
                    ps.setLong(3, now);
                    int rows = ps.executeUpdate();
                    if (rows == 0) {
                        throw new IllegalStateException(
                            "Failed to create user: " + username
                        );
                    }
                }
            }
        } catch (SQLException e) {
            if (isUniqueViolation(e)) {
                throw new DuplicateUserException(
                    "Username already exists: " + username,
                    e
                );
            }
            throw new IllegalStateException(
                "Failed to create user: " + username,
                e
            );
        }
    }

    /** Selects the stored password hash for this user, if any. */
    public Optional<String> findPasswordHash(String username) {
        String sql = "SELECT password_hash FROM users WHERE username = ?";
        Connection conn = db.connection();
        try {
            synchronized (conn) {
                try (PreparedStatement ps = conn.prepareStatement(sql)) {
                    ps.setString(1, username);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            String hash = rs.getString("password_hash");
                            if (hash != null) {
                                return Optional.of(hash);
                            }
                        }
                        return Optional.empty();
                    }
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException(
                "Failed to find password hash for user " + username,
                e
            );
        }
    }

    /** Inserts into sessions. Tokens live in SQLite so they survive a server restart. */
    public void saveToken(String token, String username) {
        String sql =
            "INSERT OR REPLACE INTO sessions (token, username, created_at) VALUES (?, ?, ?)";
        long now = System.currentTimeMillis();
        Connection conn = db.connection();
        try {
            synchronized (conn) {
                try (PreparedStatement ps = conn.prepareStatement(sql)) {
                    ps.setString(1, token);
                    ps.setString(2, username);
                    ps.setLong(3, now);
                    int rows = ps.executeUpdate();
                    if (rows == 0) {
                        throw new IllegalStateException(
                            "Failed to save token for user: " + username
                        );
                    }
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException(
                "Failed to save token for user: " + username,
                e
            );
        }
    }

    /** Selects username FROM sessions WHERE token = ? */
    public Optional<String> findUsernameByToken(String token) {
        String sql = "SELECT username FROM sessions WHERE token = ?";
        Connection conn = db.connection();
        try {
            synchronized (conn) {
                try (PreparedStatement ps = conn.prepareStatement(sql)) {
                    ps.setString(1, token);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            String foundUsername = rs.getString("username");
                            if (foundUsername != null) {
                                return Optional.of(foundUsername);
                            }
                        }
                        return Optional.empty();
                    }
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException(
                "Failed to find username for token",
                e
            );
        }
    }

    private static boolean isUniqueViolation(SQLException e) {
        String message = e.getMessage();
        return (
            message != null &&
            message.contains("UNIQUE constraint failed")
        ) || e.getErrorCode() == 19; // SQLITE_CONSTRAINT
    }
}
