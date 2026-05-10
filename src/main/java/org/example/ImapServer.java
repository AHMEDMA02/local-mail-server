package org.example;

import java.io.*;
import java.net.*;
import java.sql.*;
import java.util.*;

/**
 * IMAP4rev1 Server – RFC 3501 compliant.
 * Uses MySQL stored procedures: authenticate_user, fetch_emails, delete_email.
 * Token authentication via the RMI AuthService is used (LOGIN <user> <token>).
 * Also supports plain LOGIN <user> <password> for Thunderbird/Telnet testing.
 */
public class ImapServer {

    private static final int DEFAULT_PORT = ServerConfig.imapPort();

    static final String DB_URL  = ServerConfig.dbUrl();
    static final String DB_USER = ServerConfig.dbUser();
    static final String DB_PASS = ServerConfig.dbPassword();

    public static void main(String[] args) throws Exception {
        int port = ServerConfig.resolvePort(args, DEFAULT_PORT);
        Class.forName("com.mysql.cj.jdbc.Driver");
        try (ServerSocket server = new ServerSocket(port)) {
            System.out.println("[IMAP] Server started on port " + port);
            while (true) {
                Socket client = server.accept();
                new ImapSession(client).start();
            }
        }
    }
}

// ─────────────────────────────────────────────────────────
class ImapSession extends Thread {

    /** RFC 3501 §3: connection states */
    private enum State { NOT_AUTHENTICATED, AUTHENTICATED, SELECTED, LOGOUT }

    private State  state    = State.NOT_AUTHENTICATED;
    private final Socket socket;
    private BufferedReader in;
    private PrintWriter    out;

    private String       username;
    private List<Email>  messages     = new ArrayList<>();
    private Set<Integer> deletedSeqs  = new TreeSet<>();  // SEQ numbers marked \Deleted
    private Set<Integer> seenSeqs     = new TreeSet<>();   // SEQ numbers marked \Seen
    private String       selectedBox  = null;

    ImapSession(Socket s) { this.socket = s; }

    // ── DB helpers ────────────────────────────────────────
    private Connection conn() throws SQLException {
        return DriverManager.getConnection(ImapServer.DB_URL, ImapServer.DB_USER, ImapServer.DB_PASS);
    }

    private boolean authenticate(String user, String credential) {
        // Try stored proc authenticate_user(username, password) → BOOLEAN
        try (Connection c = conn();
             CallableStatement cs = c.prepareCall("{CALL authenticate_user(?, ?)}")) {
            cs.setString(1, user);
            cs.setString(2, credential);
            ResultSet rs = cs.executeQuery();
            if (rs.next()) return rs.getBoolean(1);
        } catch (SQLException ignored) {}

        // Fallback plain compare
        try (Connection c = conn();
             PreparedStatement ps = c.prepareStatement(
                 "SELECT password_hash FROM users WHERE username=? AND status=TRUE")) {
            ps.setString(1, user);
            ResultSet rs = ps.executeQuery();
            if (rs.next()) return credential.equals(rs.getString("password_hash"));
        } catch (SQLException e) {
            System.err.println("[IMAP] authenticate error: " + e.getMessage());
        }
        return false;
    }

    /** fetch_emails stored procedure or plain SELECT */
    private void loadMailbox() {
        messages.clear();
        deletedSeqs.clear();
        seenSeqs.clear();

        try (Connection c = conn();
             CallableStatement cs = c.prepareCall("{CALL fetch_emails(?)}")) {
            cs.setString(1, username);
            ResultSet rs = cs.executeQuery();
            while (rs.next()) addMessage(rs);
            return;
        } catch (SQLException ignored) {}

        try (Connection c = conn();
             PreparedStatement ps = c.prepareStatement(
                 "SELECT id, sender, subject, content, date_sent, read_status " +
                 "FROM emails WHERE recipient=? ORDER BY date_sent ASC")) {
            ps.setString(1, username);
            ResultSet rs = ps.executeQuery();
            while (rs.next()) {
                addMessage(rs);
                if (rs.getBoolean("read_status"))
                    seenSeqs.add(messages.size()); // last added
            }
        } catch (SQLException e) {
            System.err.println("[IMAP] loadMailbox error: " + e.getMessage());
        }
    }

    private void addMessage(ResultSet rs) throws SQLException {
        messages.add(new Email(
            rs.getInt("id"),
            rs.getString("sender"),
            rs.getString("subject"),
            rs.getString("content"),
            rs.getTimestamp("date_sent")));
    }

    private void markSeen(int dbId) {
        try (Connection c = conn();
             PreparedStatement ps = c.prepareStatement(
                 "UPDATE emails SET read_status=TRUE WHERE id=?")) {
            ps.setInt(1, dbId);
            ps.executeUpdate();
        } catch (SQLException e) {
            System.err.println("[IMAP] markSeen error: " + e.getMessage());
        }
    }

    /** delete_email stored procedure or plain DELETE */
    private void deleteEmail(int dbId) {
        try (Connection c = conn();
             CallableStatement cs = c.prepareCall("{CALL delete_email(?)}")) {
            cs.setInt(1, dbId);
            cs.execute();
            return;
        } catch (SQLException ignored) {}

        try (Connection c = conn();
             PreparedStatement ps = c.prepareStatement("DELETE FROM emails WHERE id=?")) {
            ps.setInt(1, dbId);
            ps.executeUpdate();
        } catch (SQLException e) {
            System.err.println("[IMAP] deleteEmail error: " + e.getMessage());
        }
    }

    // ── Session loop ──────────────────────────────────────
    @Override
    public void run() {
        try {
            in  = new BufferedReader(new InputStreamReader(socket.getInputStream()));
            out = new PrintWriter(socket.getOutputStream(), true);
            send("* OK IMAP4rev1 Service Ready");

            String line;
            while ((line = in.readLine()) != null) {
                System.out.println("[IMAP] C: " + line);
                String[] parts = line.split(" ", 3);
                if (parts.length < 2) { send("* BAD Empty command"); continue; }

                String tag  = parts[0];
                String cmd  = parts[1].toUpperCase();
                String args = parts.length > 2 ? parts[2] : "";

                switch (cmd) {
                    case "CAPABILITY": cmdCapability(tag); break;
                    case "LOGIN":      cmdLogin(tag, args); break;
                    case "SELECT":     cmdSelect(tag, args); break;
                    case "EXAMINE":    cmdExamine(tag, args); break;
                    case "FETCH":      cmdFetch(tag, args); break;
                    case "STORE":      cmdStore(tag, args); break;
                    case "SEARCH":     cmdSearch(tag, args); break;
                    case "EXPUNGE":    cmdExpunge(tag); break;
                    case "COPY":       send(tag + " NO COPY not supported"); break;
                    case "CLOSE":      cmdClose(tag); break;
                    case "NOOP":       send(tag + " OK NOOP completed"); break;
                    case "LOGOUT":     cmdLogout(tag); return;
                    default:           send(tag + " BAD Unknown command");
                }
            }
        } catch (IOException e) {
            System.err.println("[IMAP] Session error: " + e.getMessage());
        } finally {
            try { socket.close(); } catch (IOException ignored) {}
        }
    }

    // ── Commands ──────────────────────────────────────────

    /** RFC 3501 §6.1.1 */
    private void cmdCapability(String tag) {
        send("* CAPABILITY IMAP4rev1 LOGIN");
        send(tag + " OK CAPABILITY completed");
    }

    /** RFC 3501 §6.2.3 – LOGIN username password (or token) */
    private void cmdLogin(String tag, String args) {
        if (state != State.NOT_AUTHENTICATED) {
            send(tag + " BAD Already authenticated"); return;
        }
        String[] p = args.split(" ", 2);
        if (p.length < 2) { send(tag + " BAD Syntax: LOGIN user password"); return; }

        String user = p[0].replace("\"", "");
        String cred = p[1].replace("\"", "");

        // First try RMI token validation (honours the old ImapSession behaviour)
        boolean ok = tryTokenAuth(user, cred);
        if (!ok) ok = authenticate(user, cred);

        if (!ok) { send(tag + " NO [AUTHENTICATIONFAILED] Invalid credentials"); return; }

        username = user;
        state    = State.AUTHENTICATED;
        send(tag + " OK LOGIN completed");
    }

    /** Try the RMI AuthService token path without hard-coupling */
    private boolean tryTokenAuth(String user, String token) {
        try {
            java.rmi.registry.Registry reg =
                java.rmi.registry.LocateRegistry.getRegistry(ServerConfig.host(), ServerConfig.authPort());
            org.example.auth.AuthService auth =
                (org.example.auth.AuthService) reg.lookup("AuthService");
            return auth.validateToken(token) && user.equals(auth.getUserFromToken(token));
        } catch (Exception ignored) {
            return false;
        }
    }

    /** RFC 3501 §6.3.1 – SELECT */
    private void cmdSelect(String tag, String mailbox) {
        if (state == State.NOT_AUTHENTICATED) { send(tag + " NO Not authenticated"); return; }
        mailbox = mailbox.replace("\"", "").trim();
        if (!mailbox.equalsIgnoreCase("INBOX")) {
            send(tag + " NO [NONEXISTENT] Mailbox does not exist"); return;
        }
        loadMailbox();
        selectedBox = "INBOX";
        state       = State.SELECTED;

        send("* " + messages.size() + " EXISTS");
        send("* 0 RECENT");
        send("* OK [UNSEEN " + firstUnseen() + "] First unseen");
        send("* FLAGS (\\Seen \\Deleted \\Answered \\Flagged \\Draft)");
        send("* OK [PERMANENTFLAGS (\\Seen \\Deleted)] Permanent flags");
        send(tag + " OK [READ-WRITE] SELECT completed");
    }

    /** RFC 3501 §6.3.2 – EXAMINE (read-only SELECT) */
    private void cmdExamine(String tag, String mailbox) {
        if (state == State.NOT_AUTHENTICATED) { send(tag + " NO Not authenticated"); return; }
        mailbox = mailbox.replace("\"", "").trim();
        if (!mailbox.equalsIgnoreCase("INBOX")) {
            send(tag + " NO [NONEXISTENT] Mailbox does not exist"); return;
        }
        loadMailbox();
        selectedBox = "INBOX";
        state       = State.SELECTED;

        send("* " + messages.size() + " EXISTS");
        send("* 0 RECENT");
        send("* FLAGS (\\Seen \\Deleted \\Answered \\Flagged \\Draft)");
        send(tag + " OK [READ-ONLY] EXAMINE completed");
    }

    /** RFC 3501 §6.4.5 – FETCH */
    private void cmdFetch(String tag, String args) {
        if (state != State.SELECTED) { send(tag + " BAD No mailbox selected"); return; }
        String[] p = args.split(" ", 2);
        if (p.length < 2) { send(tag + " BAD Syntax: FETCH <seq> <items>"); return; }

        List<Integer> seqs = parseSequenceSet(p[0]);
        String items = p[1].toUpperCase();

        for (int seq : seqs) {
            if (seq < 1 || seq > messages.size()) continue;
            Email e    = messages.get(seq - 1);
            boolean wasSeen = seenSeqs.contains(seq);
            StringBuilder resp = new StringBuilder("* " + seq + " FETCH (");

            if (items.contains("FLAGS")) {
                resp.append("FLAGS (").append(buildFlags(seq)).append(") ");
            }
            if (items.contains("ENVELOPE")) {
                resp.append("ENVELOPE (\"").append(e.date).append("\" \"")
                    .append(e.subject).append("\" ((NIL NIL \"").append(e.sender)
                    .append("\" NIL)) NIL NIL NIL NIL NIL NIL) ");
            }
            if (items.contains("BODY[]") || items.contains("RFC822")) {
                String raw = formatMessage(e);
                resp.append("BODY[] {").append(raw.length()).append("}\r\n").append(raw);
                // Mark as seen
                if (!wasSeen) {
                    seenSeqs.add(seq);
                    markSeen(e.id);
                    send("* " + seq + " FETCH (FLAGS (" + buildFlags(seq) + "))");
                }
            }
            if (items.contains("BODY[HEADER]")) {
                String hdr = "From: " + e.sender + "\r\nTo: " + username + "\r\nSubject: " + e.subject
                           + "\r\nDate: " + e.date + "\r\n\r\n";
                resp.append("BODY[HEADER] {").append(hdr.length()).append("}\r\n").append(hdr);
            }
            if (items.contains("BODY[TEXT]")) {
                resp.append("BODY[TEXT] {").append(e.content.length()).append("}\r\n").append(e.content);
            }
            if (items.contains("RFC822.SIZE")) {
                resp.append("RFC822.SIZE ").append(formatMessage(e).length()).append(" ");
            }
            if (items.contains("INTERNALDATE")) {
                resp.append("INTERNALDATE \"").append(e.date).append("\" ");
            }

            resp.append(")");
            send(resp.toString().trim());
        }
        send(tag + " OK FETCH completed");
    }

    /** RFC 3501 §6.4.6 – STORE */
    private void cmdStore(String tag, String args) {
        if (state != State.SELECTED) { send(tag + " BAD No mailbox selected"); return; }
        String[] p = args.split(" ", 3);
        if (p.length < 3) { send(tag + " BAD Syntax: STORE <seq> <flags-action> <flags>"); return; }

        List<Integer> seqs   = parseSequenceSet(p[0]);
        String action = p[1].toUpperCase();
        String flags  = p[2].toUpperCase();

        for (int seq : seqs) {
            if (seq < 1 || seq > messages.size()) continue;
            if (flags.contains("\\DELETED")) {
                if (action.startsWith("+")) {
                    deletedSeqs.add(seq);
                } else if (action.startsWith("-")) {
                    deletedSeqs.remove(seq);
                } else {
                    deletedSeqs.clear();
                    deletedSeqs.add(seq);
                }
            }
            if (flags.contains("\\SEEN")) {
                if (action.startsWith("+")) {
                    seenSeqs.add(seq);
                    markSeen(messages.get(seq - 1).id);
                } else if (action.startsWith("-")) {
                    seenSeqs.remove(seq);
                }
            }
            if (!action.contains(".SILENT")) {
                send("* " + seq + " FETCH (FLAGS (" + buildFlags(seq) + "))");
            }
        }
        send(tag + " OK STORE completed");
    }

    /** RFC 3501 §6.4.4 – SEARCH */
    private void cmdSearch(String tag, String args) {
        if (state != State.SELECTED) { send(tag + " BAD No mailbox selected"); return; }
        StringBuilder result = new StringBuilder("* SEARCH");

        String upper = args.toUpperCase();
        for (int i = 0; i < messages.size(); i++) {
            Email e = messages.get(i);
            int seq = i + 1;
            boolean match = false;

            if (upper.equals("ALL"))        match = true;
            else if (upper.equals("UNSEEN")) match = !seenSeqs.contains(seq);
            else if (upper.equals("SEEN"))   match =  seenSeqs.contains(seq);
            else if (upper.startsWith("SUBJECT")) {
                String kw = args.replaceFirst("(?i)SUBJECT\\s+", "").replace("\"","");
                match = e.subject.toLowerCase().contains(kw.toLowerCase());
            } else if (upper.startsWith("FROM")) {
                String kw = args.replaceFirst("(?i)FROM\\s+", "").replace("\"","");
                match = e.sender.toLowerCase().contains(kw.toLowerCase());
            } else if (upper.startsWith("TEXT")) {
                String kw = args.replaceFirst("(?i)TEXT\\s+", "").replace("\"","");
                match = e.content.toLowerCase().contains(kw.toLowerCase())
                     || e.subject.toLowerCase().contains(kw.toLowerCase());
            } else {
                match = true; // Default: all
            }
            if (match) result.append(" ").append(seq);
        }
        send(result.toString());
        send(tag + " OK SEARCH completed");
    }

    /** RFC 3501 §6.4.3 – EXPUNGE: permanently removes \Deleted messages */
    private void cmdExpunge(String tag) {
        if (state != State.SELECTED) { send(tag + " BAD No mailbox selected"); return; }
        List<Integer> sorted = new ArrayList<>(deletedSeqs);
        Collections.sort(sorted, Collections.reverseOrder());
        for (int seq : sorted) {
            if (seq >= 1 && seq <= messages.size()) {
                Email e = messages.get(seq - 1);
                deleteEmail(e.id);
                messages.remove(seq - 1);
                send("* " + seq + " EXPUNGE");
                System.out.println("[IMAP] Expunged id=" + e.id);
            }
        }
        deletedSeqs.clear();
        // Re-number seenSeqs (simplified: rebuild)
        send(tag + " OK EXPUNGE completed");
    }

    /** RFC 3501 §6.4.2 – CLOSE: same as EXPUNGE + deselect, silently */
    private void cmdClose(String tag) {
        if (state == State.SELECTED) {
            List<Integer> sorted = new ArrayList<>(deletedSeqs);
            Collections.sort(sorted, Collections.reverseOrder());
            for (int seq : sorted) {
                if (seq >= 1 && seq <= messages.size()) {
                    deleteEmail(messages.get(seq - 1).id);
                    messages.remove(seq - 1);
                }
            }
            deletedSeqs.clear();
            selectedBox = null;
            state = State.AUTHENTICATED;
        }
        send(tag + " OK CLOSE completed");
    }

    /** RFC 3501 §6.1.3 – LOGOUT */
    private void cmdLogout(String tag) {
        state = State.LOGOUT;
        send("* BYE IMAP4rev1 Server logging out");
        send(tag + " OK LOGOUT completed");
        try { socket.close(); } catch (IOException ignored) {}
    }

    // ── Helpers ───────────────────────────────────────────
    private void send(String msg) {
        System.out.println("[IMAP] S: " + msg);
        out.println(msg);
    }

    private String formatMessage(Email e) {
        return "From: " + e.sender + "\r\n"
             + "To: " + username + "\r\n"
             + "Subject: " + e.subject + "\r\n"
             + "Date: " + e.date + "\r\n"
             + "\r\n"
             + e.content;
    }

    private String buildFlags(int seq) {
        List<String> f = new ArrayList<>();
        if (seenSeqs.contains(seq))    f.add("\\Seen");
        if (deletedSeqs.contains(seq)) f.add("\\Deleted");
        return String.join(" ", f);
    }

    private int firstUnseen() {
        for (int i = 1; i <= messages.size(); i++)
            if (!seenSeqs.contains(i)) return i;
        return messages.size();
    }

    /**
     * Parses RFC 3501 sequence sets: "1", "1:3", "1,3,5", "*"
     */
    private List<Integer> parseSequenceSet(String spec) {
        List<Integer> result = new ArrayList<>();
        for (String part : spec.split(",")) {
            if (part.contains(":")) {
                String[] range = part.split(":");
                int lo = range[0].equals("*") ? messages.size() : Integer.parseInt(range[0]);
                int hi = range[1].equals("*") ? messages.size() : Integer.parseInt(range[1]);
                for (int i = Math.min(lo,hi); i <= Math.max(lo,hi); i++) result.add(i);
            } else {
                int n = part.equals("*") ? messages.size() : Integer.parseInt(part);
                result.add(n);
            }
        }
        return result;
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
