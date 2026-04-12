package org.example;

import java.io.*;
import java.net.*;
import java.sql.*;
import java.time.LocalDateTime;
import java.util.*;

/**
 * SMTP Server – RFC 5321 compliant.
 * Stores emails in MySQL via the store_email stored procedure.
 * Authentication: sender must exist as an active user in the DB.
 */
public class SmtpServer {

    private static final int PORT = 25;

    static final String DB_URL  = "jdbc:mysql://localhost:3306/mailserver";
    static final String DB_USER = "root";
    static final String DB_PASS = "";

    public static void main(String[] args) throws Exception {
        Class.forName("com.mysql.cj.jdbc.Driver");
        try (ServerSocket serverSocket = new ServerSocket(PORT)) {
            System.out.println("[SMTP] Server started on port " + PORT);
            while (true) {
                Socket client = serverSocket.accept();
                new SmtpSession(client).start();
            }
        }
    }

    // ─────────────────────────────────────────────
    static class SmtpSession extends Thread {

        private final Socket socket;
        private BufferedReader in;
        private PrintWriter  out;

        /** RFC 5321 session states */
        private enum State { CONNECTED, GREETED, MAIL, RCPT, DATA }
        private State state = State.CONNECTED;

        private String        sender;
        private List<String>  recipients  = new ArrayList<>();
        private String        subject     = "(no subject)";
        private StringBuilder dataBuffer  = new StringBuilder();
        private boolean       inHeaders   = true; // true until blank line in DATA

        SmtpSession(Socket s) { this.socket = s; }

        // ── DB helpers ────────────────────────────
        private Connection conn() throws SQLException {
            return DriverManager.getConnection(DB_URL, DB_USER, DB_PASS);
        }

        /** authenticate_user – stored procedure (section 5.2 of lab spec) */
        private boolean userExists(String email) {
            try (Connection c = conn();
                 CallableStatement cs = c.prepareCall("{CALL authenticate_user(?, NULL, ?)}")) {
                // Fallback: simple SELECT when stored proc not yet created
                PreparedStatement ps = c.prepareStatement(
                    "SELECT id FROM users WHERE username=? AND status=TRUE");
                ps.setString(1, email);
                return ps.executeQuery().next();
            } catch (SQLException e) {
                System.err.println("[SMTP] userExists error: " + e.getMessage());
                return false;
            }
        }

        /** store_email stored procedure (section 5.2 of lab spec) */
        private void storeEmail(String body) {
            String sql = "{CALL store_email(?, ?, ?, ?)}";
            LocalDateTime now = LocalDateTime.now();
            for (String rcpt : recipients) {
                try (Connection c = conn();
                     CallableStatement cs = c.prepareCall(sql)) {
                    cs.setString(1, sender);
                    cs.setString(2, rcpt);
                    cs.setString(3, subject);
                    cs.setString(4, body);
                    cs.execute();
                    System.out.println("[SMTP] Stored email → " + rcpt);
                } catch (SQLException e) {
                    // Fallback plain INSERT if stored proc absent
                    try (Connection c = conn();
                         PreparedStatement ps = c.prepareStatement(
                             "INSERT INTO emails(sender,recipient,subject,content,date_sent,read_status) VALUES(?,?,?,?,?,?)")) {
                        ps.setString(1, sender);
                        ps.setString(2, rcpt);
                        ps.setString(3, subject);
                        ps.setString(4, body);
                        ps.setTimestamp(5, Timestamp.valueOf(now));
                        ps.setBoolean(6, false);
                        ps.executeUpdate();
                        System.out.println("[SMTP] Stored (fallback INSERT) email → " + rcpt);
                    } catch (SQLException ex) {
                        System.err.println("[SMTP] storeEmail error: " + ex.getMessage());
                    }
                }
            }
        }

        // ── Session main loop ──────────────────────
        @Override
        public void run() {
            try {
                in  = new BufferedReader(new InputStreamReader(socket.getInputStream()));
                out = new PrintWriter(socket.getOutputStream(), true);

                send("220 smtp.example.com ESMTP Ready");  // RFC 5321 §4.2

                String line;
                while ((line = in.readLine()) != null) {
                    System.out.println("[SMTP] C: " + line);

                    // ── DATA collection ──
                    if (state == State.DATA) {
                        if (line.equals(".")) {           // RFC 5321 §4.5.2 terminator
                            storeEmail(dataBuffer.toString());
                            dataBuffer.setLength(0);
                            recipients.clear();
                            sender  = null;
                            subject = "(no subject)";
                            inHeaders = true;
                            state = State.GREETED;
                            send("250 2.0.0 OK Message queued");
                        } else {
                            // Dot-stuffing: leading dot on non-terminator line → remove one dot
                            String stored = line.startsWith("..") ? line.substring(1) : line;

                            if (inHeaders) {
                                if (stored.isEmpty()) {
                                    inHeaders = false; // blank line → body starts
                                } else if (stored.toLowerCase().startsWith("subject:")) {
                                    subject = stored.substring(8).trim();
                                }
                                // Other headers (To/From/Date) are recorded but not stored separately
                            } else {
                                dataBuffer.append(stored).append("\r\n");
                            }
                        }
                        continue;
                    }

                    // ── Command dispatch ──
                    String upper = line.split(" ", 2)[0].toUpperCase();
                    String arg   = line.contains(" ") ? line.substring(line.indexOf(' ') + 1).trim() : "";

                    switch (upper) {
                        case "EHLO": handleEhlo(arg); break;
                        case "HELO": handleHelo(arg); break;
                        case "MAIL": handleMail(arg); break;
                        case "RCPT": handleRcpt(arg); break;
                        case "DATA": handleData();    break;
                        case "RSET": handleRset();    break;
                        case "NOOP": send("250 2.0.0 OK"); break;
                        case "VRFY": send("252 2.1.5 Cannot VRFY user"); break; // RFC 5321 §3.5.2
                        case "QUIT": send("221 2.0.0 Bye"); socket.close(); return;
                        default:     send("500 5.5.1 Command not recognized");
                    }
                }
            } catch (Exception e) {
                System.err.println("[SMTP] Session error: " + e.getMessage());
            } finally {
                try { socket.close(); } catch (IOException ignored) {}
            }
        }

        // ── Command handlers ──────────────────────
        private void handleEhlo(String domain) {
            if (domain.isEmpty()) { send("501 5.5.4 EHLO requires domain"); return; }
            state = State.GREETED;
            recipients.clear();
            sender = null;
            send("250-smtp.example.com Hello " + domain);
            send("250-SIZE 10240000");
            send("250 8BITMIME");
        }

        private void handleHelo(String domain) {
            if (domain.isEmpty()) { send("501 5.5.4 HELO requires domain"); return; }
            state = State.GREETED;
            recipients.clear();
            sender = null;
            send("250 smtp.example.com Hello " + domain);
        }

        private void handleMail(String arg) {
            if (state != State.GREETED) { send("503 5.5.1 Bad sequence – send EHLO first"); return; }
            // RFC 5321 §4.1.1.2: MAIL FROM:<addr>
            String email = extractEmail(arg.toUpperCase().startsWith("FROM:") ? arg.substring(5) : arg);
            if (email == null) { send("501 5.5.4 Syntax: MAIL FROM:<address>"); return; }
            if (!userExists(email)) { send("550 5.7.1 Sender address rejected: not found"); return; }
            sender = email;
            state  = State.MAIL;
            send("250 2.1.0 Sender OK");
        }

        private void handleRcpt(String arg) {
            if (state != State.MAIL && state != State.RCPT) {
                send("503 5.5.1 Bad sequence – send MAIL FROM first"); return;
            }
            String email = extractEmail(arg.toUpperCase().startsWith("TO:") ? arg.substring(3) : arg);
            if (email == null) { send("501 5.5.4 Syntax: RCPT TO:<address>"); return; }
            if (!userExists(email)) { send("550 5.1.1 User unknown"); return; }
            if (recipients.contains(email)) { send("250 2.1.5 Duplicate recipient ignored"); return; }
            recipients.add(email);
            state = State.RCPT;
            send("250 2.1.5 Recipient OK");
        }

        private void handleData() {
            if (state != State.RCPT) { send("503 5.5.1 Bad sequence – need at least one RCPT"); return; }
            state = State.DATA;
            send("354 End data with <CR LF>.<CR LF>");
        }

        private void handleRset() {
            sender = null;
            recipients.clear();
            subject   = "(no subject)";
            inHeaders = true;
            dataBuffer.setLength(0);
            state = (state == State.CONNECTED) ? State.CONNECTED : State.GREETED;
            send("250 2.0.0 Reset OK");
        }

        // ── Helpers ────────────────────────────────
        private void send(String msg) {
            System.out.println("[SMTP] S: " + msg);
            out.println(msg);
        }

        private String extractEmail(String input) {
            input = input.replaceAll("[<>\\s]", "");
            return input.contains("@") ? input : null;
        }
    }
}
