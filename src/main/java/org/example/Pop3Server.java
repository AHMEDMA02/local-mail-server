package org.example;

import java.io.*;
import java.net.*;
import java.sql.*;
import java.util.*;

/**
 * POP3 Server – RFC 1939 compliant.
 * Uses MySQL stored procedures: authenticate_user, fetch_emails, delete_email.
 */
public class Pop3Server {

    private static final int DEFAULT_PORT = ServerConfig.pop3Port();

    static final String DB_URL  = ServerConfig.dbUrl();
    static final String DB_USER = ServerConfig.dbUser();
    static final String DB_PASS = ServerConfig.dbPassword();

    public static void main(String[] args) throws Exception {
        int port = ServerConfig.resolvePort(args, DEFAULT_PORT);
        Class.forName("com.mysql.cj.jdbc.Driver");
        try (ServerSocket serverSocket = new ServerSocket(port)) {
            System.out.println("[POP3] Server started on port " + port);
            while (true) {
                Socket client = serverSocket.accept();
                new Pop3Session(client).start();
            }
        }
    }
}

// ─────────────────────────────────────────────────────────
class Pop3Session extends Thread {

    private final Socket socket;
    private BufferedReader in;
    private PrintWriter    out;

    /** RFC 1939 states: AUTHORIZATION → TRANSACTION → UPDATE */
    private enum State { AUTHORIZATION, TRANSACTION, UPDATE }
    private State state = State.AUTHORIZATION;

    private String       username;
    private List<Email>  emails        = new ArrayList<>();
    private List<Boolean> deleteMarks  = new ArrayList<>();

    Pop3Session(Socket s) { this.socket = s; }

    // ── DB helpers ────────────────────────────────────────
    private Connection conn() throws SQLException {
        return DriverManager.getConnection(Pop3Server.DB_URL, Pop3Server.DB_USER, Pop3Server.DB_PASS);
    }

    /**
     * authenticate_user stored procedure.
     * Falls back to plain SELECT if procedure not defined.
     */
    private boolean authenticate(String user, String pass) {
        // Try stored procedure first
        try (Connection c = conn();
             CallableStatement cs = c.prepareCall("{CALL authenticate_user(?, ?)}")) {
            cs.setString(1, user);
            cs.setString(2, pass);
            ResultSet rs = cs.executeQuery();
            if (rs.next()) return rs.getBoolean(1);
        } catch (SQLException ignored) { /* fallback below */ }

        // Fallback: plain comparison (replace with BCrypt in production)
        try (Connection c = conn();
             PreparedStatement ps = c.prepareStatement(
                 "SELECT password_hash FROM users WHERE username=? AND status=TRUE")) {
            ps.setString(1, user);
            ResultSet rs = ps.executeQuery();
            if (rs.next()) return pass.equals(rs.getString("password_hash"));
        } catch (SQLException e) {
            System.err.println("[POP3] authenticate error: " + e.getMessage());
        }
        return false;
    }

    /**
     * fetch_emails stored procedure.
     * Falls back to plain SELECT if procedure not defined.
     */
    private void loadEmails() {
        emails.clear();
        deleteMarks.clear();

        // Try stored procedure
        try (Connection c = conn();
             CallableStatement cs = c.prepareCall("{CALL fetch_emails(?)}")) {
            cs.setString(1, username);
            ResultSet rs = cs.executeQuery();
            while (rs.next()) addEmail(rs);
            return;
        } catch (SQLException ignored) { /* fallback below */ }

        // Fallback plain SELECT
        try (Connection c = conn();
             PreparedStatement ps = c.prepareStatement(
                 "SELECT id, sender, subject, content, date_sent FROM emails " +
                 "WHERE recipient=? ORDER BY date_sent ASC")) {
            ps.setString(1, username);
            ResultSet rs = ps.executeQuery();
            while (rs.next()) addEmail(rs);
        } catch (SQLException e) {
            System.err.println("[POP3] loadEmails error: " + e.getMessage());
        }
    }

    private void addEmail(ResultSet rs) throws SQLException {
        emails.add(new Email(
            rs.getInt("id"),
            rs.getString("sender"),
            rs.getString("subject"),
            rs.getString("content"),
            rs.getTimestamp("date_sent")));
        deleteMarks.add(false);
    }

    /**
     * delete_email stored procedure.
     * Falls back to plain DELETE if procedure not defined.
     */
    private void deleteEmail(int id) {
        try (Connection c = conn();
             CallableStatement cs = c.prepareCall("{CALL delete_email(?)}")) {
            cs.setInt(1, id);
            cs.execute();
            return;
        } catch (SQLException ignored) { /* fallback below */ }

        try (Connection c = conn();
             PreparedStatement ps = c.prepareStatement("DELETE FROM emails WHERE id=?")) {
            ps.setInt(1, id);
            ps.executeUpdate();
        } catch (SQLException e) {
            System.err.println("[POP3] deleteEmail error: " + e.getMessage());
        }
    }

    // ── Session loop ──────────────────────────────────────
    @Override
    public void run() {
        try {
            in  = new BufferedReader(new InputStreamReader(socket.getInputStream()));
            out = new PrintWriter(socket.getOutputStream(), true);

            send("+OK POP3 server ready <" + System.nanoTime() + "@example.com>");

            String line;
            while ((line = in.readLine()) != null) {
                System.out.println("[POP3] C: " + line);
                String[] parts = line.split(" ", 2);
                String cmd = parts[0].toUpperCase();
                String arg = parts.length > 1 ? parts[1].trim() : "";

                switch (cmd) {
                    case "USER": cmdUser(arg); break;
                    case "PASS": cmdPass(arg); break;
                    case "STAT": cmdStat();   break;
                    case "LIST": cmdList(arg); break;
                    case "RETR": cmdRetr(arg); break;
                    case "DELE": cmdDele(arg); break;
                    case "RSET": cmdRset();   break;
                    case "TOP":  cmdTop(arg);  break;
                    case "UIDL": cmdUidl(arg); break;
                    case "NOOP": send("+OK"); break;
                    case "QUIT": cmdQuit(); return;
                    default: send("-ERR Unknown command");
                }
            }
        } catch (IOException e) {
            System.err.println("[POP3] Connection error: " + e.getMessage());
        } finally {
            try { socket.close(); } catch (IOException ignored) {}
        }
    }

    // ── Command implementations ───────────────────────────
    private void cmdUser(String arg) {
        if (state != State.AUTHORIZATION) { send("-ERR Already authenticated"); return; }
        if (arg.isEmpty()) { send("-ERR Missing username"); return; }
        username = arg;
        send("+OK User accepted");
    }

    private void cmdPass(String arg) {
        if (state != State.AUTHORIZATION) { send("-ERR Already authenticated"); return; }
        if (username == null)  { send("-ERR Send USER first"); return; }
        if (arg.isEmpty())     { send("-ERR Missing password"); return; }

        if (!authenticate(username, arg)) {
            username = null;
            send("-ERR Authentication failed");
            return;
        }
        loadEmails();
        state = State.TRANSACTION;
        send("+OK Mailbox locked, " + emails.size() + " messages (" + totalOctets() + " octets)");
    }

    private void cmdStat() {
        if (state != State.TRANSACTION) { send("-ERR Not in TRANSACTION state"); return; }
        long active = countActive();
        long size   = activeOctets();
        send("+OK " + active + " " + size);
    }

    private void cmdList(String arg) {
        if (state != State.TRANSACTION) { send("-ERR Not in TRANSACTION state"); return; }
        if (!arg.isEmpty()) {
            // Single message listing
            try {
                int idx = Integer.parseInt(arg) - 1;
                if (idx < 0 || idx >= emails.size() || deleteMarks.get(idx)) {
                    send("-ERR No such message"); return;
                }
                send("+OK " + (idx + 1) + " " + octetCount(emails.get(idx)));
            } catch (NumberFormatException e) { send("-ERR Invalid message number"); }
        } else {
            // Scan listing – RFC 1939 §5
            send("+OK " + countActive() + " messages (" + activeOctets() + " octets)");
            for (int i = 0; i < emails.size(); i++) {
                if (!deleteMarks.get(i))
                    out.println((i + 1) + " " + octetCount(emails.get(i)));
            }
            out.println(".");
        }
    }

    private void cmdRetr(String arg) {
        if (state != State.TRANSACTION) { send("-ERR Not in TRANSACTION state"); return; }
        try {
            int idx = Integer.parseInt(arg) - 1;
            if (idx < 0 || idx >= emails.size() || deleteMarks.get(idx)) {
                send("-ERR No such message"); return;
            }
            Email e = emails.get(idx);
            String raw = formatMessage(e);
            send("+OK " + raw.length() + " octets");
            // Dot-stuffing: any line starting with '.' gets an extra dot (RFC 1939 §3)
            for (String ln : raw.split("\r\n", -1)) {
                out.println(ln.startsWith(".") ? "." + ln : ln);
            }
            out.println(".");
        } catch (NumberFormatException e) { send("-ERR Invalid message number"); }
    }

    private void cmdDele(String arg) {
        if (state != State.TRANSACTION) { send("-ERR Not in TRANSACTION state"); return; }
        try {
            int idx = Integer.parseInt(arg) - 1;
            if (idx < 0 || idx >= emails.size()) { send("-ERR No such message"); return; }
            if (deleteMarks.get(idx))             { send("-ERR Message already deleted"); return; }
            deleteMarks.set(idx, true);
            send("+OK Message " + (idx + 1) + " marked for deletion");
        } catch (NumberFormatException e) { send("-ERR Invalid message number"); }
    }

    private void cmdRset() {
        if (state != State.TRANSACTION) { send("-ERR Not in TRANSACTION state"); return; }
        for (int i = 0; i < deleteMarks.size(); i++) deleteMarks.set(i, false);
        send("+OK Deletion marks cleared");
    }

    /** RFC 1939 optional TOP command */
    private void cmdTop(String arg) {
        if (state != State.TRANSACTION) { send("-ERR Not in TRANSACTION state"); return; }
        String[] p = arg.split(" ");
        if (p.length < 2) { send("-ERR Syntax: TOP msg n"); return; }
        try {
            int idx   = Integer.parseInt(p[0]) - 1;
            int lines = Integer.parseInt(p[1]);
            if (idx < 0 || idx >= emails.size() || deleteMarks.get(idx)) {
                send("-ERR No such message"); return;
            }
            Email e = emails.get(idx);
            send("+OK");
            out.println("From: " + e.sender);
            out.println("Subject: " + e.subject);
            out.println("Date: " + e.date);
            out.println();
            String[] bodyLines = e.content.split("\r\n|\n");
            for (int i = 0; i < Math.min(lines, bodyLines.length); i++)
                out.println(bodyLines[i]);
            out.println(".");
        } catch (NumberFormatException e) { send("-ERR Invalid arguments"); }
    }

    /** RFC 1939 optional UIDL command */
    private void cmdUidl(String arg) {
        if (state != State.TRANSACTION) { send("-ERR Not in TRANSACTION state"); return; }
        if (!arg.isEmpty()) {
            try {
                int idx = Integer.parseInt(arg) - 1;
                if (idx < 0 || idx >= emails.size() || deleteMarks.get(idx)) {
                    send("-ERR No such message"); return;
                }
                send("+OK " + (idx + 1) + " " + emails.get(idx).id);
            } catch (NumberFormatException e) { send("-ERR Invalid message number"); }
        } else {
            send("+OK");
            for (int i = 0; i < emails.size(); i++) {
                if (!deleteMarks.get(i))
                    out.println((i + 1) + " " + emails.get(i).id);
            }
            out.println(".");
        }
    }

    private void cmdQuit() {
        if (state == State.TRANSACTION) {
            // UPDATE state: apply deletions
            for (int i = 0; i < emails.size(); i++) {
                if (deleteMarks.get(i)) {
                    deleteEmail(emails.get(i).id);
                    System.out.println("[POP3] Deleted email id=" + emails.get(i).id);
                }
            }
        }
        send("+OK POP3 server signing off");
        state = State.UPDATE;
        try { socket.close(); } catch (IOException ignored) {}
    }

    // ── Helpers ───────────────────────────────────────────
    private void send(String msg) {
        System.out.println("[POP3] S: " + msg);
        out.println(msg);
    }

    private String formatMessage(Email e) {
        return "From: " + e.sender + "\r\n"
             + "Subject: " + e.subject + "\r\n"
             + "Date: " + e.date + "\r\n"
             + "\r\n"
             + e.content;
    }

    private int octetCount(Email e) { return formatMessage(e).length(); }

    private long totalOctets() {
        return emails.stream().mapToLong(this::octetCount).sum();
    }
    private long activeOctets() {
        long sum = 0;
        for (int i = 0; i < emails.size(); i++)
            if (!deleteMarks.get(i)) sum += octetCount(emails.get(i));
        return sum;
    }
    private long countActive() {
        return deleteMarks.stream().filter(d -> !d).count();
    }

    // ── Email DTO ─────────────────────────────────────────
    static class Email {
        final int       id;
        final String    sender, subject, content;
        final Timestamp date;
        Email(int id, String sender, String subject, String content, Timestamp date) {
            this.id = id; this.sender = sender; this.subject = subject;
            this.content = content; this.date = date;
        }
    }
}
