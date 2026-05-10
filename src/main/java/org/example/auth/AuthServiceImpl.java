package org.example.auth;

import org.example.ServerConfig;

import java.rmi.RemoteException;
import java.rmi.server.UnicastRemoteObject;
import java.sql.*;
import java.util.*;

/**
 * RMI Authentication Service implementation.
 * Connects to MySQL and uses stored procedures where defined.
 * Stored procedures used: authenticate_user, update_password.
 * Falls back to plain SQL for CREATE / DELETE / LIST.
 *
 * NOTE: passwords are stored as plain text here to match the lab's minimal setup.
 * In production, replace with BCrypt: BCrypt.hashpw(password, BCrypt.gensalt()).
 */
public class AuthServiceImpl extends UnicastRemoteObject implements AuthService {

    private final TokenManager tokens;

    private static final String DB_URL  = ServerConfig.dbUrl();
    private static final String DB_USER = ServerConfig.dbUser();
    private static final String DB_PASS = ServerConfig.dbPassword();

    protected AuthServiceImpl() throws RemoteException {
        super();
        tokens = new TokenManager();
        try {
            Class.forName("com.mysql.cj.jdbc.Driver");
        } catch (ClassNotFoundException e) {
            throw new RemoteException("MySQL driver not found", e);
        }
    }

    private Connection conn() throws SQLException {
        return DriverManager.getConnection(DB_URL, DB_USER, DB_PASS);
    }

    // ── AuthService interface ──────────────────────────────

    /**
     * RFC: authenticate_user(username, password) stored procedure.
     * Returns a session token on success, null on failure.
     */
    @Override
    public String login(String username, String password) throws RemoteException {
        // Try stored procedure
        try (Connection c = conn();
             CallableStatement cs = c.prepareCall("{CALL authenticate_user(?, ?)}")) {
            cs.setString(1, username);
            cs.setString(2, password);
            ResultSet rs = cs.executeQuery();
            if (rs.next() && rs.getBoolean(1)) return tokens.createToken(username);
        } catch (SQLException ignored) { /* fallback */ }

        // Fallback plain SELECT
        try (Connection c = conn();
             PreparedStatement ps = c.prepareStatement(
                 "SELECT id FROM users WHERE username=? AND password_hash=? AND status=TRUE")) {
            ps.setString(1, username);
            ps.setString(2, password);
            ResultSet rs = ps.executeQuery();
            if (rs.next()) return tokens.createToken(username);
        } catch (SQLException e) {
            System.err.println("[Auth] login error: " + e.getMessage());
        }
        return null;
    }

    @Override
    public boolean validateToken(String token) throws RemoteException {
        return tokens.validate(token);
    }

    @Override
    public String getUserFromToken(String token) throws RemoteException {
        return tokens.getUser(token);
    }

    @Override
    public void logout(String token) throws RemoteException {
        tokens.remove(token);
    }

    /**
     * Creates a new user in the DB.
     * Inserts with status=TRUE (active).
     */
    @Override
    public boolean createUser(String username, String password) throws RemoteException {
        String sql = "INSERT INTO users(username, password_hash, status, created_at) VALUES(?,?,TRUE,NOW())";
        try (Connection c = conn();
             PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, username);
            ps.setString(2, password);
            ps.executeUpdate();
            System.out.println("[Auth] Created user: " + username);
            return true;
        } catch (SQLException e) {
            System.err.println("[Auth] createUser error: " + e.getMessage());
            return false;
        }
    }

    /**
     * update_password stored procedure (lab section 5.2).
     * Falls back to plain UPDATE.
     */
    @Override
    public boolean updateUser(String username, String password) throws RemoteException {
        // Try stored procedure
        try (Connection c = conn();
             CallableStatement cs = c.prepareCall("{CALL update_password(?, ?)}")) {
            cs.setString(1, username);
            cs.setString(2, password);
            cs.execute();
            System.out.println("[Auth] Password updated (proc) for: " + username);
            return true;
        } catch (SQLException ignored) { /* fallback */ }

        // Fallback plain UPDATE
        try (Connection c = conn();
             PreparedStatement ps = c.prepareStatement(
                 "UPDATE users SET password_hash=? WHERE username=?")) {
            ps.setString(1, password);
            ps.setString(2, username);
            boolean ok = ps.executeUpdate() > 0;
            if (ok) System.out.println("[Auth] Password updated for: " + username);
            return ok;
        } catch (SQLException e) {
            System.err.println("[Auth] updateUser error: " + e.getMessage());
            return false;
        }
    }

    @Override
    public boolean deleteUser(String username) throws RemoteException {
        // Invalidate any active tokens first
        tokens.removeByUser(username);
        try (Connection c = conn();
             PreparedStatement ps = c.prepareStatement(
                 "DELETE FROM users WHERE username=?")) {
            ps.setString(1, username);
            boolean ok = ps.executeUpdate() > 0;
            if (ok) System.out.println("[Auth] Deleted user: " + username);
            return ok;
        } catch (SQLException e) {
            System.err.println("[Auth] deleteUser error: " + e.getMessage());
            return false;
        }
    }

    @Override
    public List<String> listUsers() throws RemoteException {
        List<String> list = new ArrayList<>();
        try (Connection c = conn();
             PreparedStatement ps = c.prepareStatement(
                 "SELECT username FROM users ORDER BY username")) {
            ResultSet rs = ps.executeQuery();
            while (rs.next()) list.add(rs.getString(1));
        } catch (SQLException e) {
            System.err.println("[Auth] listUsers error: " + e.getMessage());
        }
        return list;
    }
}
