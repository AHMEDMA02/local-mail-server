package org.example.auth;

import java.io.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.json.JSONObject;

public class TokenManager {
    private final File file = new File("tokens.json");
    private final Map<String, String> sessions = new ConcurrentHashMap<>();

    public TokenManager() {
        load();
    }

    private synchronized void load() {
        try {
            if (!file.exists()) { save(); return; }
            String content = new String(java.nio.file.Files.readAllBytes(file.toPath()));
            if (content.isEmpty()) return;
            JSONObject json = new JSONObject(content);
            JSONObject t = json.getJSONObject("tokens");
            for (String key : t.keySet())
                sessions.put(key, t.getString(key));
        } catch (Exception e) { e.printStackTrace(); }
    }

    private synchronized void save() {
        try {
            JSONObject root = new JSONObject();
            root.put("tokens", new JSONObject(sessions));
            try (PrintWriter pw = new PrintWriter(file)) {
                pw.write(root.toString(4));
            }
        } catch (Exception e) { e.printStackTrace(); }
    }

    public String createToken(String username) {
        String token = UUID.randomUUID().toString();
        sessions.put(token, username);
        save();
        return token;
    }

    public boolean validate(String token) {
        load(); // re-read from file each time
        return sessions.containsKey(token);
    }

    public String getUser(String token) {
        load();
        return sessions.get(token);
    }

    public void remove(String token) {
        sessions.remove(token);
        save();
    }
}