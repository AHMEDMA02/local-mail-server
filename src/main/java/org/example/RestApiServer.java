package org.example;

import com.sun.net.httpserver.*;
import org.example.auth.AuthService;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.sql.*;
import java.util.*;

/**
 * REST API Server – bridges the Web UI to SMTP/IMAP services via raw sockets.
 * Zero direct DB access from any handler — everything goes through SMTP or IMAP.
 *
 * Endpoints:
 *   POST   /api/login              body: username=x&password=y
 *   POST   /api/logout             header: X-Token
 *   GET    /api/inbox              header: X-Token
 *   GET    /api/email?id=N         header: X-Token
 *   POST   /api/send               header: X-Token, body: to=x&subject=y&body=z
 *   DELETE /api/email?id=N         header: X-Token
 *   GET    /api/me                 header: X-Token
 */
public class RestApiServer {

    private static final int PORT = 8080;

    // ── IMAP / SMTP coordinates ───────────────────────────────────────────────
    private static final String IMAP_HOST = "localhost";
    private static final int    IMAP_PORT = 143;
    private static final String SMTP_HOST = "localhost";
    private static final int    SMTP_PORT = 25;

    // ── Passwords are resolved via token→username, then looked up in AuthService.
    //    For the IMAP fallback we reuse the same plain password the IMAP server
    //    already validated when the session was created.
    //    We store it at login time so handlers never touch the DB.
    private static final Map<String, String> tokenPasswords =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static AuthService authService;

    public static void main(String[] args) throws Exception {
        // Connect to RMI Auth service
        try {
            Registry registry = LocateRegistry.getRegistry("localhost", 1099);
            authService = (AuthService) registry.lookup("AuthService");
            System.out.println("[API] Connected to RMI AuthService");
        } catch (Exception e) {
            System.err.println("[API] WARNING: RMI AuthService unavailable: " + e.getMessage());
        }

        HttpServer server = HttpServer.create(new InetSocketAddress(PORT), 0);
        server.createContext("/api/login",  new LoginHandler());
        server.createContext("/api/logout", new LogoutHandler());
        server.createContext("/api/inbox",  new InboxHandler());
        server.createContext("/api/email",  new EmailHandler());
        server.createContext("/api/send",   new SendHandler());
        server.createContext("/api/me",     new MeHandler());
        server.createContext("/",           new StaticHandler());
        server.setExecutor(java.util.concurrent.Executors.newFixedThreadPool(10));
        server.start();
        System.out.println("[API] REST Server running on http://localhost:" + PORT);
    }

    // ── In-memory token store (fallback when RMI is unavailable) ─────────────
    private static final Map<String, String> localTokens =
            new java.util.concurrent.ConcurrentHashMap<>();

    // ── Auth helpers ──────────────────────────────────────────────────────────

    /**
     * Login: try RMI first, then validate credentials directly against the IMAP
     * server (no DB).  The plain-text password is kept in-memory so that
     * subsequent IMAP commands can authenticate on behalf of the user.
     */
    static String doLoginAuth(String username, String password) throws Exception {
        // 1. Try RMI
        if (authService != null) {
            try {
                String tok = authService.login(username, password);
                if (tok != null) {
                    tokenPasswords.put(tok, password); // cache for later IMAP use
                    return tok;
                }
            } catch (Exception e) {
                System.err.println("[API] RMI login failed, falling back to IMAP: " + e.getMessage());
            }
        }

        // 2. Fallback: validate by opening a real IMAP session
        try (ImapSession imap = new ImapSession(username, password)) {
            if (!imap.login()) return null; // bad credentials
        }

        String tok = UUID.randomUUID().toString();
        localTokens.put(tok, username);
        tokenPasswords.put(tok, password);
        System.out.println("[API] Local token issued for: " + username);
        return tok;
    }

    /** Resolve token → username. */
    static String resolveUser(String token) {
        if (token == null || token.isBlank()) return null;
        if (authService != null) {
            try {
                String user = authService.getUserFromToken(token);
                if (user != null) return user;
            } catch (Exception ignored) {}
        }
        return localTokens.get(token);
    }

    /** Resolve token → plain-text password (needed for re-auth on each IMAP socket). */
    static String resolvePassword(String token) {
        return token != null ? tokenPasswords.get(token) : null;
    }

    /** Logout. */
    static void doLogoutAuth(String token) {
        if (token == null) return;
        if (authService != null) {
            try { authService.logout(token); } catch (Exception ignored) {}
        }
        localTokens.remove(token);
        tokenPasswords.remove(token);
    }

    // ── HTTP helpers ──────────────────────────────────────────────────────────

    static void json(HttpExchange ex, int code, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        ex.getResponseHeaders().set("Access-Control-Allow-Headers", "X-Token, Content-Type");
        ex.getResponseHeaders().set("Access-Control-Allow-Methods", "GET,POST,DELETE,OPTIONS");
        ex.sendResponseHeaders(code, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.getResponseBody().close();
    }

    static void ok(HttpExchange ex, String json) throws IOException { json(ex, 200, json); }
    static void err(HttpExchange ex, int c, String msg) throws IOException {
        json(ex, c, "{\"error\":\"" + esc(msg) + "\"}");
    }

    static Map<String, String> parseForm(String body) {
        Map<String, String> map = new LinkedHashMap<>();
        if (body == null || body.isBlank()) return map;
        for (String pair : body.split("&")) {
            String[] kv = pair.split("=", 2);
            try {
                map.put(URLDecoder.decode(kv[0], "UTF-8"),
                        kv.length > 1 ? URLDecoder.decode(kv[1], "UTF-8") : "");
            } catch (Exception ignored) {}
        }
        return map;
    }

    static String readBody(HttpExchange ex) throws IOException {
        return new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    }

    static String token(HttpExchange ex) {
        String h = ex.getRequestHeaders().getFirst("X-Token");
        return h != null ? h.trim() : null;
    }

    static String esc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
    }

    static boolean handleOptions(HttpExchange ex) throws IOException {
        if (ex.getRequestMethod().equalsIgnoreCase("OPTIONS")) {
            ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
            ex.getResponseHeaders().set("Access-Control-Allow-Headers", "X-Token, Content-Type");
            ex.getResponseHeaders().set("Access-Control-Allow-Methods", "GET,POST,DELETE,OPTIONS");
            ex.sendResponseHeaders(204, -1);
            return true;
        }
        return false;
    }

    // ════════════════════════════════════════════════════════════════════════
    // Reusable IMAP session helper
    // ════════════════════════════════════════════════════════════════════════

    /**
     * A lightweight, auto-closeable IMAP session over a raw TCP socket.
     * Tag counter increments per command so responses are unambiguous.
     *
     * Usage:
     *   try (ImapSession imap = new ImapSession(user, pass)) {
     *       imap.login();
     *       imap.select("INBOX");
     *       List<String> lines = imap.fetch("1:*", "...");
     *       imap.store(seq, "+FLAGS", "\\Deleted");
     *       imap.expunge();
     *   }
     */
    static class ImapSession implements AutoCloseable {
        private final Socket       socket;
        private final BufferedReader reader;
        private final PrintWriter    writer;
        private final String         user;
        private final String         password;
        private int tagCounter = 0;

        ImapSession(String user, String password) throws IOException {
            this.user     = user;
            this.password = password;
            socket  = new Socket(IMAP_HOST, IMAP_PORT);
            reader  = new BufferedReader(new InputStreamReader(socket.getInputStream(),
                                                               StandardCharsets.UTF_8));
            writer  = new PrintWriter(socket.getOutputStream(), true);

            // Consume the greeting line
            String greeting = reader.readLine();
            if (greeting == null || !greeting.contains("* OK"))
                throw new IOException("IMAP greeting failed: " + greeting);
        }

        private String nextTag() { return "T" + (++tagCounter); }

        /**
         * Send a command and collect all response lines up to and including
         * the tagged completion line.  Returns only the untagged lines.
         */
        List<String> cmd(String command) throws IOException {
            String tag = nextTag();
            writer.println(tag + " " + command);

            List<String> untagged = new ArrayList<>();
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith(tag + " OK"))   return untagged;
                if (line.startsWith(tag + " NO") ||
                    line.startsWith(tag + " BAD"))
                    throw new IOException("IMAP error for [" + command + "]: " + line);
                untagged.add(line);
            }
            throw new IOException("IMAP connection closed unexpectedly");
        }

        /**
         * Like cmd() but also returns literal continuation lines.
         * Needed for FETCH where the server sends {N} octets inline.
         */
        List<String> cmdRaw(String command) throws IOException {
            String tag = nextTag();
            writer.println(tag + " " + command);

            List<String> lines = new ArrayList<>();
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith(tag + " OK"))   return lines;
                if (line.startsWith(tag + " NO") ||
                    line.startsWith(tag + " BAD"))
                    throw new IOException("IMAP error for [" + command + "]: " + line);
                lines.add(line);
            }
            throw new IOException("IMAP connection closed unexpectedly");
        }

        /** LOGIN — returns false if credentials are rejected. */
        boolean login() {
            try {
                cmd("LOGIN " + user + " " + password);
                return true;
            } catch (IOException e) {
                return false;
            }
        }

        /** SELECT a mailbox.  Returns the EXISTS count (-1 on parse error). */
        int select(String mailbox) throws IOException {
            List<String> lines = cmd("SELECT " + mailbox);
            for (String l : lines) {
                if (l.contains("EXISTS")) {
                    try { return Integer.parseInt(l.trim().split(" ")[1]); }
                    catch (Exception ignored) {}
                }
            }
            return -1;
        }

        /** FETCH a sequence set with a data item list.  Returns raw response lines. */
        List<String> fetch(String seqSet, String dataItems) throws IOException {
            return cmdRaw("FETCH " + seqSet + " " + dataItems);
        }

        /** UID FETCH — same but using UIDs. */
        List<String> uidFetch(String uid, String dataItems) throws IOException {
            return cmdRaw("UID FETCH " + uid + " " + dataItems);
        }

        /** STORE flags on a sequence number (e.g. "+FLAGS (\\Deleted)"). */
        void store(int seq, String flagOp, String flags) throws IOException {
            cmd("STORE " + seq + " " + flagOp + " (" + flags + ")");
        }

        /** UID STORE flags. */
        void uidStore(int uid, String flagOp, String flags) throws IOException {
            cmd("UID STORE " + uid + " " + flagOp + " (" + flags + ")");
        }

        /** EXPUNGE — permanently removes messages flagged \\Deleted. */
        void expunge() throws IOException { cmd("EXPUNGE"); }

        /** LOGOUT and close the socket. */
        @Override
        public void close() {
            try { writer.println(nextTag() + " LOGOUT"); } catch (Exception ignored) {}
            try { socket.close(); } catch (Exception ignored) {}
        }
    }

    // ════════════════════════════════════════════════════════════════════════
    // POST /api/login  { username, password } → { token, username }
    // ════════════════════════════════════════════════════════════════════════
    static class LoginHandler implements HttpHandler {
        @Override public void handle(HttpExchange ex) throws IOException {
            if (handleOptions(ex)) return;
            if (!ex.getRequestMethod().equalsIgnoreCase("POST")) { err(ex,405,"POST only"); return; }
            Map<String,String> p = parseForm(readBody(ex));
            String user = p.get("username"), pass = p.get("password");
            if (user == null || pass == null) { err(ex,400,"Missing username or password"); return; }
            try {
                String tok = doLoginAuth(user, pass);
                if (tok == null) { err(ex,401,"Invalid credentials"); return; }
                ok(ex, "{\"token\":\"" + tok + "\",\"username\":\"" + esc(user) + "\"}");
            } catch (Exception e) { err(ex,500,e.getMessage()); }
        }
    }

    // ════════════════════════════════════════════════════════════════════════
    // POST /api/logout
    // ════════════════════════════════════════════════════════════════════════
    static class LogoutHandler implements HttpHandler {
        @Override public void handle(HttpExchange ex) throws IOException {
            if (handleOptions(ex)) return;
            String tok = token(ex);
            if (tok != null) doLogoutAuth(tok);
            ok(ex, "{\"status\":\"logged out\"}");
        }
    }

    // ════════════════════════════════════════════════════════════════════════
    // GET /api/me
    // ════════════════════════════════════════════════════════════════════════
    static class MeHandler implements HttpHandler {
        @Override public void handle(HttpExchange ex) throws IOException {
            if (handleOptions(ex)) return;
            String user = resolveUser(token(ex));
            if (user == null) { err(ex,401,"Unauthorized"); return; }
            ok(ex, "{\"username\":\"" + esc(user) + "\"}");
        }
    }

    // ════════════════════════════════════════════════════════════════════════
    // GET /api/inbox  →  [{ id, sender, subject, date, read }]
    //
    // Uses IMAP FETCH 1:* (FLAGS BODY[HEADER.FIELDS (FROM SUBJECT DATE)])
    // "id" is the IMAP sequence number (1-based).
    // ════════════════════════════════════════════════════════════════════════
    static class InboxHandler implements HttpHandler {
        @Override public void handle(HttpExchange ex) throws IOException {
            if (handleOptions(ex)) return;
            if (!ex.getRequestMethod().equalsIgnoreCase("GET")) { err(ex,405,"GET only"); return; }

            String tok  = token(ex);
            String user = resolveUser(tok);
            String pass = resolvePassword(tok);
            if (user == null || pass == null) { err(ex,401,"Unauthorized"); return; }

            StringBuilder sb = new StringBuilder("[");
            boolean first = true;

            try (ImapSession imap = new ImapSession(user, pass)) {
                if (!imap.login()) { err(ex,401,"IMAP authentication failed"); return; }
                imap.select("INBOX");

                // Fetch flags + headers for every message in one round-trip
                List<String> lines = imap.fetch("1:*",
                        "(FLAGS BODY.PEEK[HEADER.FIELDS (FROM SUBJECT DATE)])");

                int    currentSeq = -1;
                boolean isRead    = false;
                String  from      = "";
                String  subject   = "";
                String  date      = "";

                for (String line : lines) {
                    // ── New message block: "* N FETCH (...)"
                    if (line.startsWith("* ") && line.contains(" FETCH ")) {
                        // Flush previous message if any
                        if (currentSeq > 0) {
                            if (!first) sb.append(",");
                            appendMsgSummary(sb, currentSeq, from, subject, date, isRead);
                            first = false;
                        }
                        // Parse sequence number
                        try { currentSeq = Integer.parseInt(line.split(" ")[1]); }
                        catch (Exception ignored) { currentSeq = -1; }
                        isRead = line.contains("\\Seen");
                        from = subject = date = "";
                        continue;
                    }

                    // ── FLAGS continuation (separate untagged line some servers send)
                    if (line.startsWith("* ") && line.contains("FLAGS")) {
                        isRead = line.contains("\\Seen");
                        continue;
                    }

                    // ── Header lines
                    String lower = line.toLowerCase();
                    if      (lower.startsWith("from:"))    from    = line.substring(5).trim();
                    else if (lower.startsWith("subject:")) subject = line.substring(8).trim();
                    else if (lower.startsWith("date:"))    date    = line.substring(5).trim();
                }

                // Flush the last message
                if (currentSeq > 0) {
                    if (!first) sb.append(",");
                    appendMsgSummary(sb, currentSeq, from, subject, date, isRead);
                }

            } catch (IOException e) {
                err(ex, 500, "IMAP error: " + e.getMessage());
                return;
            }

            sb.append("]");
            ok(ex, sb.toString());
        }

        private void appendMsgSummary(StringBuilder sb, int seq,
                                       String from, String subject,
                                       String date, boolean read) {
            sb.append("{\"id\":").append(seq)
              .append(",\"sender\":\"").append(esc(from)).append("\"")
              .append(",\"subject\":\"").append(esc(subject)).append("\"")
              .append(",\"date\":\"").append(esc(date)).append("\"")
              .append(",\"read\":").append(read).append("}");
        }
    }

    // ════════════════════════════════════════════════════════════════════════
    // GET    /api/email?id=N  → full email (fetches body, marks \\Seen via IMAP)
    // DELETE /api/email?id=N  → marks \\Deleted + EXPUNGE via IMAP
    // ════════════════════════════════════════════════════════════════════════
    static class EmailHandler implements HttpHandler {
        @Override public void handle(HttpExchange ex) throws IOException {
            if (handleOptions(ex)) return;

            String tok  = token(ex);
            String user = resolveUser(tok);
            String pass = resolvePassword(tok);
            if (user == null || pass == null) { err(ex,401,"Unauthorized"); return; }

            int id = parseId(ex.getRequestURI().getQuery());
            if (id < 0) { err(ex,400,"Missing or invalid id parameter"); return; }

            String method = ex.getRequestMethod().toUpperCase();

            if (method.equals("GET")) {
                fetchEmail(ex, user, pass, id);
            } else if (method.equals("DELETE")) {
                deleteEmail(ex, user, pass, id);
            } else {
                err(ex, 405, "GET or DELETE only");
            }
        }

        // ── GET: fetch the full message then mark as \\Seen ──────────────────
        private void fetchEmail(HttpExchange ex, String user, String pass, int seq)
                throws IOException {
            try (ImapSession imap = new ImapSession(user, pass)) {
                if (!imap.login()) { err(ex,401,"IMAP authentication failed"); return; }
                imap.select("INBOX");

                // ① Fetch headers + body in one command
                List<String> lines = imap.fetch(
                        String.valueOf(seq),
                        "(FLAGS BODY[HEADER.FIELDS (FROM TO SUBJECT DATE)] BODY[TEXT])");

                // ② Parse the flat line stream
                String from    = "";
                String to      = "";
                String subject = "";
                String date    = "";
                StringBuilder bodyBuf = new StringBuilder();
                boolean inTextBody = false;
                boolean isRead  = false;

                for (String line : lines) {
                    if (line.startsWith("* ") && line.contains("FLAGS"))
                        isRead = line.contains("\\Seen");

                    String lower = line.toLowerCase();
                    if      (lower.startsWith("from:"))    { from    = line.substring(5).trim(); inTextBody = false; }
                    else if (lower.startsWith("to:"))      { to      = line.substring(3).trim(); inTextBody = false; }
                    else if (lower.startsWith("subject:")) { subject = line.substring(8).trim(); inTextBody = false; }
                    else if (lower.startsWith("date:"))    { date    = line.substring(5).trim(); inTextBody = false; }
                    else if (line.equals(")"))             { inTextBody = false; }
                    else if (line.contains("BODY[TEXT]")) { inTextBody = true; }
                    else if (inTextBody)                   { bodyBuf.append(line).append("\n"); }
                }

                if (from.isEmpty() && subject.isEmpty()) {
                    err(ex, 404, "Email not found at sequence " + seq);
                    return;
                }

                // ③ Mark as \Seen (only if not already read)
                if (!isRead) imap.store(seq, "+FLAGS", "\\Seen");

                String json = "{\"id\":"     + seq
                    + ",\"sender\":\""  + esc(from)            + "\""
                    + ",\"to\":\""      + esc(to)              + "\""
                    + ",\"subject\":\"" + esc(subject)         + "\""
                    + ",\"content\":\"" + esc(bodyBuf.toString().trim()) + "\""
                    + ",\"date\":\""    + esc(date)            + "\""
                    + ",\"read\":"      + true                 + "}";

                ok(ex, json);

            } catch (IOException e) {
                err(ex, 500, "IMAP error: " + e.getMessage());
            }
        }

        // ── DELETE: set \\Deleted flag then EXPUNGE ───────────────────────────
        private void deleteEmail(HttpExchange ex, String user, String pass, int seq)
                throws IOException {
            try (ImapSession imap = new ImapSession(user, pass)) {
                if (!imap.login()) { err(ex,401,"IMAP authentication failed"); return; }
                imap.select("INBOX");

                // STORE \Deleted flag
                imap.store(seq, "+FLAGS", "\\Deleted");

                // EXPUNGE — flushes all \Deleted messages from the mailbox
                imap.expunge();

                ok(ex, "{\"status\":\"deleted\",\"id\":" + seq + "}");

            } catch (IOException e) {
                err(ex, 500, "IMAP error: " + e.getMessage());
            }
        }

        private int parseId(String query) {
            if (query == null) return -1;
            for (String p : query.split("&"))
                if (p.startsWith("id=")) try { return Integer.parseInt(p.substring(3)); }
                                         catch (Exception ignored) {}
            return -1;
        }
    }

    // ════════════════════════════════════════════════════════════════════════
    // POST /api/send  → SMTP socket (unchanged in behaviour, cleaned up)
    // ════════════════════════════════════════════════════════════════════════
    static class SendHandler implements HttpHandler {
        @Override public void handle(HttpExchange ex) throws IOException {
            if (handleOptions(ex)) return;
            if (!ex.getRequestMethod().equalsIgnoreCase("POST")) { err(ex,405,"POST only"); return; }
            String user = resolveUser(token(ex));
            if (user == null) { err(ex,401,"Unauthorized"); return; }

            Map<String,String> p = parseForm(readBody(ex));
            String to      = p.get("to");
            String subject = p.get("subject");
            String body    = p.get("body");
            if (to == null || body == null) { err(ex,400,"Missing to or body"); return; }
            if (subject == null) subject = "(no subject)";

            try {
                sendViaSMTP(user, to, subject, body);
                ok(ex, "{\"status\":\"sent\",\"to\":\"" + esc(to) + "\"}");
            } catch (Exception e) {
                err(ex, 502, "SMTP error: " + e.getMessage());
            }
        }

        private void sendViaSMTP(String from, String to, String subject, String body)
                throws IOException {
            try (Socket smtp = new Socket(SMTP_HOST, SMTP_PORT);
                 BufferedReader r = new BufferedReader(
                         new InputStreamReader(smtp.getInputStream(), StandardCharsets.UTF_8));
                 PrintWriter w = new PrintWriter(smtp.getOutputStream(), true)) {

                smtpExpect(r, "220");
                w.println("EHLO webmail.local");
                // consume multi-line EHLO response
                String line;
                while ((line = r.readLine()) != null) if (line.startsWith("250 ")) break;

                w.println("MAIL FROM:<" + from + ">"); smtpExpect(r, "250");
                w.println("RCPT TO:<"   + to   + ">"); smtpExpect(r, "250");
                w.println("DATA");                      smtpExpect(r, "354");

                w.println("From: " + from);
                w.println("To: " + to);
                w.println("Subject: " + subject);
                w.println();
                for (String l : body.split("\n"))
                    w.println(l.startsWith(".") ? "." + l : l);

                w.println(".");                         smtpExpect(r, "250");
                w.println("QUIT");
            }
        }

        private void smtpExpect(BufferedReader r, String code) throws IOException {
            String line = r.readLine();
            System.out.println("[API→SMTP] " + line);
            if (line == null || !line.startsWith(code))
                throw new IOException("SMTP unexpected: " + line);
        }
    }

    // ════════════════════════════════════════════════════════════════════════
    // Static file handler
    // ════════════════════════════════════════════════════════════════════════
    static class StaticHandler implements HttpHandler {
        @Override public void handle(HttpExchange ex) throws IOException {
            InputStream is = RestApiServer.class.getResourceAsStream("/webmail/index.html");
            if (is == null) {
                java.io.File f = new java.io.File("webmail/index.html");
                if (!f.exists()) { err(ex, 404, "index.html not found"); return; }
                is = new java.io.FileInputStream(f);
            }
            byte[] bytes = is.readAllBytes();
            ex.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
            ex.sendResponseHeaders(200, bytes.length);
            ex.getResponseBody().write(bytes);
            ex.getResponseBody().close();
        }
    }
}