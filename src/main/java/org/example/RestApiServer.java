package org.example;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.example.auth.AuthService;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

public class RestApiServer {

    private static final int DEFAULT_PORT = ServerConfig.apiPort();
    private static final String IMAP_HOST = ServerConfig.host();
    private static final int IMAP_PORT = ServerConfig.imapPort();
    private static final String SMTP_HOST = ServerConfig.host();
    private static final int SMTP_PORT = ServerConfig.smtpPort();

    private static final Map<String, String> localTokens = new ConcurrentHashMap<>();
    private static final Map<String, String> tokenPasswords = new ConcurrentHashMap<>();

    private static volatile int runtimeApiPort = DEFAULT_PORT;
    private static AuthService authService;

    public static void main(String[] args) throws Exception {
        runtimeApiPort = ServerConfig.resolvePort(args, DEFAULT_PORT);
        connectAuthService();

        HttpServer server = HttpServer.create(new InetSocketAddress(runtimeApiPort), 0);
        server.createContext("/api/login", new LoginHandler());
        server.createContext("/api/logout", new LogoutHandler());
        server.createContext("/api/inbox", new InboxHandler());
        server.createContext("/api/email", new EmailHandler());
        server.createContext("/api/send", new SendHandler());
        server.createContext("/api/me", new MeHandler());
        server.createContext("/api/config", new ConfigHandler());
        server.createContext("/", new StaticHandler());
        server.setExecutor(Executors.newFixedThreadPool(12));
        server.start();

        System.out.println("[API] REST server running on http://" + ServerConfig.host() + ":" + runtimeApiPort);
        System.out.println("[API] SMTP " + SMTP_HOST + ":" + SMTP_PORT + " | IMAP " + IMAP_HOST + ":" + IMAP_PORT);
    }

    private static void connectAuthService() {
        try {
            Registry registry = LocateRegistry.getRegistry(ServerConfig.host(), ServerConfig.authPort());
            authService = (AuthService) registry.lookup("AuthService");
            System.out.println("[API] Connected to AuthService on port " + ServerConfig.authPort());
        } catch (Exception error) {
            authService = null;
            System.err.println("[API] AuthService unavailable, IMAP fallback will be used: " + error.getMessage());
        }
    }

    static String doLoginAuth(String username, String password) throws Exception {
        if (authService != null) {
            try {
                String token = authService.login(username, password);
                if (token != null) {
                    tokenPasswords.put(token, password);
                    return token;
                }
            } catch (Exception error) {
                System.err.println("[API] RMI login failed, using IMAP fallback: " + error.getMessage());
            }
        }

        try (ImapSession imap = new ImapSession(username, password)) {
            if (!imap.login()) {
                return null;
            }
        }

        String token = UUID.randomUUID().toString();
        localTokens.put(token, username);
        tokenPasswords.put(token, password);
        return token;
    }

    static String resolveUser(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        if (authService != null) {
            try {
                String user = authService.getUserFromToken(token);
                if (user != null) {
                    return user;
                }
            } catch (Exception ignored) {
            }
        }
        return localTokens.get(token);
    }

    static String resolvePassword(String token) {
        return token != null ? tokenPasswords.get(token) : null;
    }

    static void doLogoutAuth(String token) {
        if (token == null || token.isBlank()) {
            return;
        }
        if (authService != null) {
            try {
                authService.logout(token);
            } catch (Exception ignored) {
            }
        }
        localTokens.remove(token);
        tokenPasswords.remove(token);
    }

    static void json(HttpExchange exchange, int code, String payload) throws IOException {
        byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        exchange.getResponseHeaders().set("Access-Control-Allow-Headers", "X-Token, Content-Type");
        exchange.getResponseHeaders().set("Access-Control-Allow-Methods", "GET,POST,DELETE,OPTIONS");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(code, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.getResponseBody().close();
    }

    static void html(HttpExchange exchange, int code, byte[] payload) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(code, payload.length);
        exchange.getResponseBody().write(payload);
        exchange.getResponseBody().close();
    }

    static void ok(HttpExchange exchange, String payload) throws IOException {
        json(exchange, 200, payload);
    }

    static void err(HttpExchange exchange, int code, String message) throws IOException {
        json(exchange, code, "{\"error\":\"" + esc(message) + "\"}");
    }

    static String readBody(HttpExchange exchange) throws IOException {
        return new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    }

    static Map<String, String> parseForm(String body) {
        Map<String, String> map = new LinkedHashMap<>();
        if (body == null || body.isBlank()) {
            return map;
        }
        for (String pair : body.split("&")) {
            String[] parts = pair.split("=", 2);
            try {
                String key = URLDecoder.decode(parts[0], StandardCharsets.UTF_8);
                String value = parts.length > 1
                    ? URLDecoder.decode(parts[1], StandardCharsets.UTF_8)
                    : "";
                map.put(key, value);
            } catch (Exception ignored) {
            }
        }
        return map;
    }

    static String token(HttpExchange exchange) {
        String header = exchange.getRequestHeaders().getFirst("X-Token");
        return header != null ? header.trim() : null;
    }

    static boolean handleOptions(HttpExchange exchange) throws IOException {
        if (!"OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
            return false;
        }
        exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        exchange.getResponseHeaders().set("Access-Control-Allow-Headers", "X-Token, Content-Type");
        exchange.getResponseHeaders().set("Access-Control-Allow-Methods", "GET,POST,DELETE,OPTIONS");
        exchange.sendResponseHeaders(204, -1);
        return true;
    }

    static String esc(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\r", "\\r")
            .replace("\n", "\\n")
            .replace("\t", "\\t");
    }

    static class ImapSession implements AutoCloseable {
        private final Socket socket;
        private final BufferedReader reader;
        private final PrintWriter writer;
        private final String user;
        private final String password;
        private int tagCounter = 0;

        ImapSession(String user, String password) throws IOException {
            this.user = user;
            this.password = password;
            this.socket = new Socket(IMAP_HOST, IMAP_PORT);
            this.reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            this.writer = new PrintWriter(socket.getOutputStream(), true);

            String greeting = reader.readLine();
            if (greeting == null || !greeting.contains("* OK")) {
                throw new IOException("IMAP greeting failed: " + greeting);
            }
        }

        boolean login() {
            try {
                cmd("LOGIN " + user + " " + password);
                return true;
            } catch (IOException ignored) {
                return false;
            }
        }

        int select(String mailbox) throws IOException {
            List<String> lines = cmd("SELECT " + mailbox);
            for (String line : lines) {
                if (line.contains("EXISTS")) {
                    String[] parts = line.trim().split("\\s+");
                    if (parts.length > 1) {
                        try {
                            return Integer.parseInt(parts[1]);
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
            }
            return -1;
        }

        List<String> fetch(String seqSet, String items) throws IOException {
            return cmdRaw("FETCH " + seqSet + " " + items);
        }

        void store(int seq, String flagOp, String flags) throws IOException {
            cmd("STORE " + seq + " " + flagOp + " (" + flags + ")");
        }

        void expunge() throws IOException {
            cmd("EXPUNGE");
        }

        private List<String> cmd(String command) throws IOException {
            String tag = nextTag();
            writer.println(tag + " " + command);

            List<String> untagged = new ArrayList<>();
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith(tag + " OK")) {
                    return untagged;
                }
                if (line.startsWith(tag + " NO") || line.startsWith(tag + " BAD")) {
                    throw new IOException("IMAP error for [" + command + "]: " + line);
                }
                untagged.add(line);
            }
            throw new IOException("IMAP connection closed unexpectedly");
        }

        private List<String> cmdRaw(String command) throws IOException {
            String tag = nextTag();
            writer.println(tag + " " + command);

            List<String> lines = new ArrayList<>();
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith(tag + " OK")) {
                    return lines;
                }
                if (line.startsWith(tag + " NO") || line.startsWith(tag + " BAD")) {
                    throw new IOException("IMAP error for [" + command + "]: " + line);
                }
                lines.add(line);
            }
            throw new IOException("IMAP connection closed unexpectedly");
        }

        private String nextTag() {
            return "T" + (++tagCounter);
        }

        @Override
        public void close() {
            try {
                writer.println(nextTag() + " LOGOUT");
            } catch (Exception ignored) {
            }
            try {
                socket.close();
            } catch (Exception ignored) {
            }
        }
    }

    static class LoginHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleOptions(exchange)) {
                return;
            }
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                err(exchange, 405, "POST only");
                return;
            }

            Map<String, String> params = parseForm(readBody(exchange));
            String username = params.get("username");
            String password = params.get("password");
            if (username == null || password == null) {
                err(exchange, 400, "Missing username or password");
                return;
            }

            try {
                String token = doLoginAuth(username, password);
                if (token == null) {
                    err(exchange, 401, "Invalid credentials");
                    return;
                }
                ok(exchange, "{\"token\":\"" + token + "\",\"username\":\"" + esc(username) + "\"}");
            } catch (Exception error) {
                err(exchange, 500, error.getMessage());
            }
        }
    }

    static class LogoutHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleOptions(exchange)) {
                return;
            }
            doLogoutAuth(token(exchange));
            ok(exchange, "{\"status\":\"logged out\"}");
        }
    }

    static class MeHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleOptions(exchange)) {
                return;
            }
            String user = resolveUser(token(exchange));
            if (user == null) {
                err(exchange, 401, "Unauthorized");
                return;
            }
            ok(exchange, "{\"username\":\"" + esc(user) + "\"}");
        }
    }

    static class ConfigHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleOptions(exchange)) {
                return;
            }
            ok(exchange, "{"
                + "\"host\":\"" + esc(ServerConfig.host()) + "\","
                + "\"apiPort\":" + runtimeApiPort + ","
                + "\"smtpPort\":" + SMTP_PORT + ","
                + "\"pop3Port\":" + ServerConfig.pop3Port() + ","
                + "\"imapPort\":" + IMAP_PORT + ","
                + "\"authPort\":" + ServerConfig.authPort()
                + "}");
        }
    }

    static class InboxHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleOptions(exchange)) {
                return;
            }
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                err(exchange, 405, "GET only");
                return;
            }

            String sessionToken = token(exchange);
            String user = resolveUser(sessionToken);
            String pass = resolvePassword(sessionToken);
            if (user == null || pass == null) {
                err(exchange, 401, "Unauthorized");
                return;
            }

            StringBuilder json = new StringBuilder("[");
            boolean first = true;

            try (ImapSession imap = new ImapSession(user, pass)) {
                if (!imap.login()) {
                    err(exchange, 401, "IMAP authentication failed");
                    return;
                }
                imap.select("INBOX");

                List<String> lines = imap.fetch("1:*", "(FLAGS BODY[HEADER])");
                int currentSeq = -1;
                boolean isRead = false;
                String from = "";
                String subject = "";
                String date = "";

                for (String line : lines) {
                    if (line.startsWith("* ") && line.contains(" FETCH ")) {
                        if (currentSeq > 0) {
                            if (!first) {
                                json.append(",");
                            }
                            appendMsgSummary(json, currentSeq, from, subject, date, isRead);
                            first = false;
                        }
                        currentSeq = parseSequenceNumber(line);
                        isRead = line.contains("\\Seen");
                        from = "";
                        subject = "";
                        date = "";
                        continue;
                    }
                    if (line.startsWith("* ") && line.contains("FLAGS")) {
                        isRead = line.contains("\\Seen");
                        continue;
                    }
                    if (line.isBlank() || ")".equals(line.trim())) {
                        continue;
                    }

                    String lower = line.toLowerCase();
                    if (lower.startsWith("from:")) {
                        from = line.substring(5).trim();
                    } else if (lower.startsWith("subject:")) {
                        subject = line.substring(8).trim();
                    } else if (lower.startsWith("date:")) {
                        date = line.substring(5).trim();
                    }
                }

                if (currentSeq > 0) {
                    if (!first) {
                        json.append(",");
                    }
                    appendMsgSummary(json, currentSeq, from, subject, date, isRead);
                }
            } catch (IOException error) {
                err(exchange, 500, "IMAP error: " + error.getMessage());
                return;
            }

            json.append("]");
            ok(exchange, json.toString());
        }

        private void appendMsgSummary(StringBuilder json, int seq, String from, String subject, String date, boolean read) {
            json.append("{\"id\":").append(seq)
                .append(",\"sender\":\"").append(esc(from)).append("\"")
                .append(",\"subject\":\"").append(esc(subject)).append("\"")
                .append(",\"date\":\"").append(esc(date)).append("\"")
                .append(",\"read\":").append(read)
                .append("}");
        }
    }

    static class EmailHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleOptions(exchange)) {
                return;
            }

            String sessionToken = token(exchange);
            String user = resolveUser(sessionToken);
            String pass = resolvePassword(sessionToken);
            if (user == null || pass == null) {
                err(exchange, 401, "Unauthorized");
                return;
            }

            int id = parseId(exchange.getRequestURI().getQuery());
            if (id < 0) {
                err(exchange, 400, "Missing or invalid id parameter");
                return;
            }

            String method = exchange.getRequestMethod().toUpperCase();
            if ("GET".equals(method)) {
                fetchEmail(exchange, user, pass, id);
                return;
            }
            if ("DELETE".equals(method)) {
                deleteEmail(exchange, user, pass, id);
                return;
            }
            err(exchange, 405, "GET or DELETE only");
        }

        private void fetchEmail(HttpExchange exchange, String user, String pass, int seq) throws IOException {
            try (ImapSession imap = new ImapSession(user, pass)) {
                if (!imap.login()) {
                    err(exchange, 401, "IMAP authentication failed");
                    return;
                }
                imap.select("INBOX");

                List<String> lines = imap.fetch(String.valueOf(seq), "(FLAGS BODY[HEADER] BODY[TEXT])");

                String from = "";
                String to = "";
                String subject = "";
                String date = "";
                StringBuilder body = new StringBuilder();
                boolean isRead = false;
                boolean inTextBody = false;

                for (String line : lines) {
                    if (line.startsWith("* ") && line.contains("FLAGS")) {
                        isRead = line.contains("\\Seen");
                    }
                    if (line.contains("BODY[TEXT]")) {
                        inTextBody = true;
                        continue;
                    }
                    if (")".equals(line.trim())) {
                        inTextBody = false;
                        continue;
                    }

                    String lower = line.toLowerCase();
                    if (lower.startsWith("from:")) {
                        from = line.substring(5).trim();
                        inTextBody = false;
                    } else if (lower.startsWith("to:")) {
                        to = line.substring(3).trim();
                        inTextBody = false;
                    } else if (lower.startsWith("subject:")) {
                        subject = line.substring(8).trim();
                        inTextBody = false;
                    } else if (lower.startsWith("date:")) {
                        date = line.substring(5).trim();
                        inTextBody = false;
                    } else if (inTextBody) {
                        if (body.length() > 0) {
                            body.append("\n");
                        }
                        body.append(line);
                    }
                }

                if (from.isEmpty() && subject.isEmpty() && body.isEmpty()) {
                    err(exchange, 404, "Email not found at sequence " + seq);
                    return;
                }

                if (!isRead) {
                    imap.store(seq, "+FLAGS", "\\Seen");
                }

                ok(exchange, "{"
                    + "\"id\":" + seq + ","
                    + "\"sender\":\"" + esc(from) + "\","
                    + "\"to\":\"" + esc(to) + "\","
                    + "\"subject\":\"" + esc(subject) + "\","
                    + "\"content\":\"" + esc(body.toString()) + "\","
                    + "\"date\":\"" + esc(date) + "\","
                    + "\"read\":true"
                    + "}");
            } catch (IOException error) {
                err(exchange, 500, "IMAP error: " + error.getMessage());
            }
        }

        private void deleteEmail(HttpExchange exchange, String user, String pass, int seq) throws IOException {
            try (ImapSession imap = new ImapSession(user, pass)) {
                if (!imap.login()) {
                    err(exchange, 401, "IMAP authentication failed");
                    return;
                }
                imap.select("INBOX");
                imap.store(seq, "+FLAGS", "\\Deleted");
                imap.expunge();
                ok(exchange, "{\"status\":\"deleted\",\"id\":" + seq + "}");
            } catch (IOException error) {
                err(exchange, 500, "IMAP error: " + error.getMessage());
            }
        }

        private int parseId(String query) {
            if (query == null || query.isBlank()) {
                return -1;
            }
            for (String pair : query.split("&")) {
                if (pair.startsWith("id=")) {
                    try {
                        return Integer.parseInt(pair.substring(3));
                    } catch (NumberFormatException ignored) {
                        return -1;
                    }
                }
            }
            return -1;
        }
    }

    static class SendHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleOptions(exchange)) {
                return;
            }
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                err(exchange, 405, "POST only");
                return;
            }

            String user = resolveUser(token(exchange));
            if (user == null) {
                err(exchange, 401, "Unauthorized");
                return;
            }

            Map<String, String> params = parseForm(readBody(exchange));
            String to = params.get("to");
            String subject = params.get("subject");
            String body = params.get("body");
            if (to == null || to.isBlank() || body == null || body.isBlank()) {
                err(exchange, 400, "Missing to or body");
                return;
            }
            if (subject == null || subject.isBlank()) {
                subject = "(no subject)";
            }

            try {
                sendViaSmtp(user, to, subject, body);
                ok(exchange, "{\"status\":\"sent\",\"to\":\"" + esc(to) + "\"}");
            } catch (IOException error) {
                err(exchange, 502, "SMTP error: " + error.getMessage());
            }
        }

        private void sendViaSmtp(String from, String to, String subject, String body) throws IOException {
            try (Socket smtp = new Socket(SMTP_HOST, SMTP_PORT);
                 BufferedReader reader = new BufferedReader(new InputStreamReader(smtp.getInputStream(), StandardCharsets.UTF_8));
                 PrintWriter writer = new PrintWriter(smtp.getOutputStream(), true)) {

                smtpExpect(reader, "220");
                writer.println("EHLO webmail.local");

                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.startsWith("250 ")) {
                        break;
                    }
                }

                writer.println("MAIL FROM:<" + from + ">");
                smtpExpect(reader, "250");
                writer.println("RCPT TO:<" + to + ">");
                smtpExpect(reader, "250");
                writer.println("DATA");
                smtpExpect(reader, "354");

                writer.println("From: " + from);
                writer.println("To: " + to);
                writer.println("Subject: " + subject);
                writer.println();
                for (String bodyLine : body.split("\\R", -1)) {
                    writer.println(bodyLine.startsWith(".") ? "." + bodyLine : bodyLine);
                }
                writer.println(".");
                smtpExpect(reader, "250");
                writer.println("QUIT");
            }
        }

        private void smtpExpect(BufferedReader reader, String code) throws IOException {
            String line = reader.readLine();
            if (line == null || !line.startsWith(code)) {
                throw new IOException("Unexpected SMTP response: " + line);
            }
        }
    }

    static class StaticHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                err(exchange, 405, "GET only");
                return;
            }

            try (InputStream input = openIndexHtml()) {
                if (input == null) {
                    err(exchange, 404, "index.html not found");
                    return;
                }
                html(exchange, 200, input.readAllBytes());
            }
        }

        private InputStream openIndexHtml() throws IOException {
            InputStream resource = RestApiServer.class.getResourceAsStream("/webmail/index.html");
            if (resource != null) {
                return resource;
            }

            File[] fallbacks = new File[] {
                new File("src/main/resources/webmail/index.html"),
                new File("src/main/java/webmail/index.html"),
                new File("webmail/index.html")
            };

            for (File file : fallbacks) {
                if (file.exists()) {
                    return new FileInputStream(file);
                }
            }
            return null;
        }
    }

    private static int parseSequenceNumber(String line) {
        String[] parts = line.split("\\s+");
        if (parts.length < 2) {
            return -1;
        }
        try {
            return Integer.parseInt(parts[1]);
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }
}
