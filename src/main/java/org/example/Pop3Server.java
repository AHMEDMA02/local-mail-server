package org.example;

import java.io.*;
import java.net.*;
import java.util.*;

public class Pop3Server {
    private static final int PORT = 110;
    public static void main(String[] args) {
        try (ServerSocket serverSocket = new ServerSocket(PORT)) {
            System.out.println("POP3 Server started on port " + PORT);
            while (true) {
                Socket clientSocket = serverSocket.accept();
                System.out.println("Connection from " + clientSocket.getInetAddress());
                new Pop3Session(clientSocket).start();
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
    }
}

class Pop3Session extends Thread {
    private final Socket socket;
    private BufferedReader in;
    private PrintWriter out;

    private String username;
    private File userDir;
    private List<File> emails;
    private boolean authenticated;
    private List<Boolean> deletionFlags;

    private static final File TOKENS_FILE = new File("tokens.json");

    public Pop3Session(Socket socket) {
        this.socket = socket;
        this.authenticated = false;
    }

    // ========== TOKEN VALIDATION (reads tokens.json directly) ==========
    private String validateToken(String token) {
        try {
            if (!TOKENS_FILE.exists()) return null;
            String content = new String(java.nio.file.Files.readAllBytes(TOKENS_FILE.toPath()));
            org.json.JSONObject json = new org.json.JSONObject(content);
            org.json.JSONObject tokens = json.getJSONObject("tokens");
            if (tokens.has(token)) return tokens.getString(token);
        } catch (Exception e) {
            System.out.println("Token validation error: " + e.getMessage());
        }
        return null;
    }

    @Override
    public void run() {
        try {
            in  = new BufferedReader(new InputStreamReader(socket.getInputStream()));
            out = new PrintWriter(socket.getOutputStream(), true);
            out.println("+OK POP3 server ready");

            String line;
            while ((line = in.readLine()) != null) {
                System.out.println("C: " + line);
                String[] parts   = line.split(" ", 2);
                String command   = parts[0].toUpperCase();
                String argument  = parts.length > 1 ? parts[1] : "";

                switch (command) {
                    case "USER": handleUser(argument); break;
                    case "PASS": handlePass(argument); break;
                    case "STAT": handleStat();         break;
                    case "LIST": handleList();         break;
                    case "RETR": handleRetr(argument); break;
                    case "DELE": handleDele(argument); break;
                    case "RSET": handleRset();         break;
                    case "QUIT": handleQuit(); return;
                    default: out.println("-ERR Unknown command"); break;
                }
            }
            if (authenticated)
                System.err.println("Connection interrupted without QUIT.");
        } catch (IOException e) {
            System.err.println("Connection error: " + e.getMessage());
        } finally {
            try { socket.close(); } catch (IOException ignored) {}
        }
    }

    // ========== USER: just store username ==========
    private void handleUser(String arg) {
        if (arg == null || arg.isEmpty()) { out.println("-ERR Missing username"); return; }
        username = arg;
        out.println("+OK User accepted, send token as PASS");
    }

    // ========== PASS: validate token from tokens.json ==========
    private void handlePass(String token) {
        if (username == null) { out.println("-ERR USER required first"); return; }

        String tokenOwner = validateToken(token);
        if (tokenOwner == null || !tokenOwner.equals(username)) {
            out.println("-ERR Authentication failed: invalid token");
            username = null; // reset for retry
            return;
        }

        // Token valid — load mailbox
        userDir = new File("mailserver/" + username);
        if (!userDir.exists()) userDir.mkdirs();

        File[] files = userDir.listFiles();
        emails = files == null ? new ArrayList<>() : new ArrayList<>(Arrays.asList(files));
        deletionFlags = new ArrayList<>();
        for (int i = 0; i < emails.size(); i++) deletionFlags.add(false);

        authenticated = true;
        System.out.println("Authenticated: " + username);
        out.println("+OK Authenticated, " + emails.size() + " messages");
    }

    private void handleStat() {
        if (!authenticated) { out.println("-ERR Authentication required"); return; }
        long size = emails.stream().mapToLong(File::length).sum();
        out.println("+OK " + emails.size() + " " + size);
    }

    private void handleList() {
        if (!authenticated) { out.println("-ERR Authentication required"); return; }
        out.println("+OK " + emails.size() + " messages");
        for (int i = 0; i < emails.size(); i++)
            out.println((i + 1) + " " + emails.get(i).length());
        out.println(".");
    }

    private void handleRetr(String arg) {
        if (!authenticated) { out.println("-ERR Authentication required"); return; }
        try {
            int index = Integer.parseInt(arg) - 1;
            if (index < 0 || index >= emails.size()) { out.println("-ERR No such message"); return; }
            File emailFile = emails.get(index);
            out.println("+OK " + emailFile.length() + " octets");
            try (BufferedReader reader = new BufferedReader(new FileReader(emailFile))) {
                String line;
                while ((line = reader.readLine()) != null) out.println(line);
            }
            out.println(".");
        } catch (Exception e) { out.println("-ERR Invalid message number"); }
    }

    private void handleDele(String arg) {
        if (!authenticated) { out.println("-ERR Authentication required"); return; }
        try {
            int index = Integer.parseInt(arg.trim()) - 1;
            if (index < 0 || index >= emails.size()) { out.println("-ERR No such message"); return; }
            if (deletionFlags.get(index)) { out.println("-ERR Message already marked for deletion"); return; }
            deletionFlags.set(index, true);
            out.println("+OK Message marked for deletion");
        } catch (Exception e) { out.println("-ERR Invalid message number"); }
    }

    private void handleRset() {
        if (!authenticated) { out.println("-ERR Authentication required"); return; }
        for (int i = 0; i < deletionFlags.size(); i++) deletionFlags.set(i, false);
        out.println("+OK Deletion marks reset");
    }

    private void handleQuit() {
        if (authenticated) {
            for (int i = deletionFlags.size() - 1; i >= 0; i--) {
                if (deletionFlags.get(i)) {
                    File f = emails.get(i);
                    if (f.delete()) System.out.println("Deleted: " + f.getName());
                    else System.err.println("Failed to delete: " + f.getName());
                }
            }
        }
        out.println("+OK POP3 server signing off");
    }
}