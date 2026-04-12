package org.example.auth;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory session token store.
 * Tokens are UUIDs mapped to usernames.
 * No file persistence — tokens are intentionally lost on server restart
 * (forces re-authentication, which is correct behaviour).
 */
public class TokenManager {

    // token → username
    private final Map<String, String> sessions = new ConcurrentHashMap<>();

    public TokenManager() {}

    /** Generate a new session token for the given user. */
    public String createToken(String username) {
        String token = UUID.randomUUID().toString();
        sessions.put(token, username);
        System.out.println("[TokenManager] Created token for: " + username);
        return token;
    }

    /** Returns true if the token exists (is active). */
    public boolean validate(String token) {
        return sessions.containsKey(token);
    }

    /** Returns the username associated with the token, or null. */
    public String getUser(String token) {
        return sessions.get(token);
    }

    /** Invalidates a single token (logout). */
    public void remove(String token) {
        String user = sessions.remove(token);
        if (user != null)
            System.out.println("[TokenManager] Removed token for: " + user);
    }

    /** Invalidates ALL tokens belonging to a user (used on deleteUser). */
    public void removeByUser(String username) {
        sessions.entrySet().removeIf(e -> {
            if (e.getValue().equals(username)) {
                System.out.println("[TokenManager] Revoked token for deleted user: " + username);
                return true;
            }
            return false;
        });
    }

    /** Returns all currently active sessions (token → user). */
    public Map<String, String> activeSessions() {
        return Collections.unmodifiableMap(sessions);
    }
}
