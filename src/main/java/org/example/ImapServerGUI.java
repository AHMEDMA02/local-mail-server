package org.example;

import javax.swing.*;
import javax.swing.border.*;
import java.awt.*;
import java.awt.event.*;
import java.io.*;
import java.net.*;
import java.sql.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.List;

/**
 * IMAP Server GUI – wraps the MySQL-backed GUIImapSession logic.
 */
public class ImapServerGUI {

    private JFrame      frame;
    private JTextArea   logArea;
    private JButton     startButton, stopButton, clearButton;
    private JLabel      clientLabel, statusLabel;
    private ServerSocket serverSocket;
    private boolean     running     = false;
    private int         clientCount = 0;
    private int         totalSessions = 0;
    private final List<Socket> clients = Collections.synchronizedList(new ArrayList<>());
    private PrintWriter logFile;

    private static final int PORT = 143;

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new ImapServerGUI().createGUI());
    }

    private void createGUI() {
        frame = new JFrame("IMAP Server — Administration");
        frame.setSize(860, 560);
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.setLayout(new BorderLayout(0, 0));

        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 6));
        top.setBackground(new Color(30, 33, 48));
        top.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, new Color(50, 55, 75)));

        startButton = styledButton("▶  Démarrer", new Color(0, 180, 120));
        stopButton  = styledButton("■  Arrêter",  new Color(200, 60, 60));
        clearButton = styledButton("⌫  Effacer",  new Color(80, 90, 120));
        stopButton.setEnabled(false);

        clientLabel = new JLabel("  Clients: 0   Sessions: 0");
        clientLabel.setForeground(new Color(120, 140, 180));
        clientLabel.setFont(new Font("Monospaced", Font.PLAIN, 12));

        statusLabel = new JLabel("●  Arrêté");
        statusLabel.setForeground(new Color(200, 60, 60));
        statusLabel.setFont(new Font("Monospaced", Font.BOLD, 12));

        top.add(statusLabel);
        top.add(Box.createHorizontalStrut(12));
        top.add(startButton);
        top.add(stopButton);
        top.add(clearButton);
        top.add(Box.createHorizontalStrut(16));
        top.add(clientLabel);

        logArea = new JTextArea();
        logArea.setEditable(false);
        logArea.setFont(new Font("JetBrains Mono", Font.PLAIN, 12));
        logArea.setBackground(new Color(10, 12, 18));
        logArea.setForeground(new Color(180, 195, 220));
        logArea.setCaretColor(new Color(255, 160, 0));
        logArea.setMargin(new Insets(8, 10, 8, 10));

        JScrollPane scroll = new JScrollPane(logArea);
        scroll.setBorder(BorderFactory.createEmptyBorder());

        JPanel statusBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 3));
        statusBar.setBackground(new Color(20, 22, 32));
        statusBar.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, new Color(40, 45, 65)));
        JLabel portLabel = new JLabel("IMAP  Port:" + PORT + "   MySQL:mailserver   Logs:logs/imap_events.log");
        portLabel.setForeground(new Color(70, 85, 120));
        portLabel.setFont(new Font("Monospaced", Font.PLAIN, 11));
        statusBar.add(portLabel);

        frame.add(top, BorderLayout.NORTH);
        frame.add(scroll, BorderLayout.CENTER);
        frame.add(statusBar, BorderLayout.SOUTH);
        frame.getContentPane().setBackground(new Color(10, 12, 18));

        startButton.addActionListener(e -> startServer());
        stopButton.addActionListener(e -> stopServer());
        clearButton.addActionListener(e -> logArea.setText(""));

        frame.setVisible(true);
        log("IMAP GUI prêt. Cliquez sur Démarrer.");
    }

    private JButton styledButton(String text, Color accent) {
        JButton b = new JButton(text);
        b.setFont(new Font("Monospaced", Font.BOLD, 12));
        b.setForeground(accent);
        b.setBackground(new Color(22, 26, 38));
        b.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(accent.darker(), 1),
            BorderFactory.createEmptyBorder(4, 14, 4, 14)));
        b.setFocusPainted(false);
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        b.addMouseListener(new MouseAdapter() {
            public void mouseEntered(MouseEvent e) { b.setBackground(new Color(35, 40, 55)); }
            public void mouseExited(MouseEvent e)  { b.setBackground(new Color(22, 26, 38)); }
        });
        return b;
    }

    public void log(String message) {
        String time = new SimpleDateFormat("HH:mm:ss").format(new java.util.Date());
        String full = "[" + time + "] [IMAP] " + message;
        SwingUtilities.invokeLater(() -> {
            logArea.append(full + "\n");
            logArea.setCaretPosition(logArea.getDocument().getLength());
        });
        if (logFile != null) logFile.println(full);
    }

    private void startServer() {
        if (running) return;
        try { Class.forName("com.mysql.cj.jdbc.Driver"); }
        catch (ClassNotFoundException e) { log("ERREUR: Driver MySQL introuvable"); return; }

        running = true;
        startButton.setEnabled(false);
        stopButton.setEnabled(true);
        statusLabel.setText("●  Actif");
        statusLabel.setForeground(new Color(255, 160, 0));

        try {
            new File("logs").mkdirs();
            logFile = new PrintWriter(new FileWriter("logs/imap_events.log", true), true);
        } catch (IOException e) { log("Impossible de créer le fichier log: " + e.getMessage()); }

        new Thread(() -> {
            try {
                serverSocket = new ServerSocket(PORT);
                log("Serveur IMAP démarré sur le port " + PORT);
                while (running) {
                    try {
                        Socket client = serverSocket.accept();
                        addClient(client);
                        log("Connexion: " + client.getRemoteSocketAddress());
                        new GUIImapSession(client, this).start();
                    } catch (SocketException e) { if (!running) break; }
                }
            } catch (IOException e) { log("Erreur serveur: " + e.getMessage()); }
        }).start();
    }

    private void stopServer() {
        running = false;
        try {
            if (serverSocket != null && !serverSocket.isClosed()) serverSocket.close();
            synchronized (clients) {
                for (Socket c : clients) try { c.close(); } catch (IOException ignored) {}
                clients.clear();
            }
            clientCount = 0; updateClientLabel();
        } catch (IOException e) { log("Erreur arrêt: " + e.getMessage()); }
        startButton.setEnabled(true); stopButton.setEnabled(false);
        statusLabel.setText("●  Arrêté"); statusLabel.setForeground(new Color(200, 60, 60));
        log("Serveur IMAP arrêté.");
        if (logFile != null) { logFile.close(); logFile = null; }
    }

    public void addClient(Socket c) {
        clients.add(c); clientCount++; totalSessions++; updateClientLabel();
    }
    public void removeClient(Socket c) {
        clients.remove(c); clientCount = Math.max(0, clientCount - 1); updateClientLabel();
    }
    private void updateClientLabel() {
        SwingUtilities.invokeLater(() ->
            clientLabel.setText("  Clients: " + clientCount + "   Sessions: " + totalSessions));
    }
    public boolean isRunning() { return running; }
}

// ════════════════════════════════════════════════════════════════════════════
// GUIImapSession — one thread per connected client
// Fixes:
//   1. All commands echo back the CLIENT's tag, not a hardcoded "a1".
//   2. FETCH handles BODY.PEEK[HEADER.FIELDS (...)] used by RestApiServer.
//   3. parseSeqSet uses safeInt() to avoid NumberFormatException crashes.
// ════════════════════════════════════════════════════════════════════════════
class GUIImapSession extends Thread {

    private final Socket        socket;
    private final ImapServerGUI gui;
    private BufferedReader in;
    private PrintWriter    out;

    private static final String DB_URL  = "jdbc:mysql://localhost:3306/mailserver";
    private static final String DB_USER = "root";
    private static final String DB_PASS = "";

    private enum State { NOT_AUTHENTICATED, AUTHENTICATED, SELECTED, LOGOUT }
    private State state = State.NOT_AUTHENTICATED;

    private String        username;
    private List<MailMsg> messages    = new ArrayList<>();
    private Set<Integer>  deletedSeqs = new TreeSet<>();
    private Set<Integer>  seenSeqs    = new TreeSet<>();

    GUIImapSession(Socket s, ImapServerGUI g) { this.socket = s; this.gui = g; }

    private String cid() { return socket.getRemoteSocketAddress().toString(); }
    private Connection conn() throws SQLException {
        return DriverManager.getConnection(DB_URL, DB_USER, DB_PASS);
    }

    // ── Auth ──────────────────────────────────────────────────────────────────
    private boolean authenticate(String user, String cred) {
        try {
            java.rmi.registry.Registry reg =
                java.rmi.registry.LocateRegistry.getRegistry("localhost", 1099);
            org.example.auth.AuthService auth =
                (org.example.auth.AuthService) reg.lookup("AuthService");
            if (auth.validateToken(cred) && user.equals(auth.getUserFromToken(cred))) return true;
        } catch (Exception ignored) {}
        try (Connection c = conn();
             PreparedStatement ps = c.prepareStatement(
                 "SELECT password_hash FROM users WHERE username=? AND status=TRUE")) {
            ps.setString(1, user);
            ResultSet rs = ps.executeQuery();
            if (rs.next()) return cred.equals(rs.getString("password_hash"));
        } catch (SQLException e) { gui.log(cid() + " Auth error: " + e.getMessage()); }
        return false;
    }

    // ── Mailbox ───────────────────────────────────────────────────────────────
    private void loadMailbox() {
        messages.clear(); deletedSeqs.clear(); seenSeqs.clear();
        try (Connection c = conn();
             PreparedStatement ps = c.prepareStatement(
                 "SELECT id,sender,subject,content,date_sent,read_status FROM emails " +
                 "WHERE recipient=? ORDER BY date_sent ASC")) {
            ps.setString(1, username);
            ResultSet rs = ps.executeQuery();
            int seq = 1;
            while (rs.next()) {
                MailMsg msg = new MailMsg(
                    rs.getInt("id"), rs.getString("sender"),
                    rs.getString("subject"), rs.getString("content"),
                    rs.getTimestamp("date_sent"));
                msg.recipient = username;
                messages.add(msg);
                if (rs.getBoolean("read_status")) seenSeqs.add(seq);
                seq++;
            }
        } catch (SQLException e) { gui.log(cid() + " loadMailbox error: " + e.getMessage()); }
    }

    private void markSeen(int dbId) {
        try (Connection c = conn();
             PreparedStatement ps = c.prepareStatement(
                 "UPDATE emails SET read_status=TRUE WHERE id=?")) {
            ps.setInt(1, dbId); ps.executeUpdate();
        } catch (SQLException e) { gui.log(cid() + " markSeen error: " + e.getMessage()); }
    }

    private void deleteEmail(int dbId) {
        try (Connection c = conn();
             PreparedStatement ps = c.prepareStatement("DELETE FROM emails WHERE id=?")) {
            ps.setInt(1, dbId); ps.executeUpdate();
        } catch (SQLException e) { gui.log(cid() + " deleteEmail error: " + e.getMessage()); }
    }

    // ── Main loop ─────────────────────────────────────────────────────────────
    @Override
    public void run() {
        try {
            in  = new BufferedReader(new InputStreamReader(socket.getInputStream()));
            out = new PrintWriter(socket.getOutputStream(), true);
            send("* OK IMAP4rev1 Service Ready");
            String line;
            while ((line = in.readLine()) != null) {
                gui.log(cid() + " C: " + line);
                String[] parts = line.split(" ", 3);
                if (parts.length < 2) { send("* BAD Empty command"); continue; }
                String tag  = parts[0];           // ← always from the client
                String cmd  = parts[1].toUpperCase();
                String args = parts.length > 2 ? parts[2] : "";
                switch (cmd) {
                    case "CAPABILITY":
                        send("* CAPABILITY IMAP4rev1 LOGIN");
                        send(tag + " OK CAPABILITY completed");
                        break;
                    case "LOGIN":   cmdLogin(tag, args);   break;
                    case "SELECT":  cmdSelect(tag, args);  break;
                    case "EXAMINE": cmdExamine(tag, args); break;
                    case "FETCH":   cmdFetch(tag, args);   break;
                    case "STORE":   cmdStore(tag, args);   break;
                    case "SEARCH":  cmdSearch(tag, args);  break;
                    case "EXPUNGE": cmdExpunge(tag);       break;
                    case "CLOSE":   cmdClose(tag);         break;
                    case "NOOP":    send(tag + " OK NOOP completed"); break;
                    case "LOGOUT":  cmdLogout(tag); return;
                    default:        send(tag + " BAD Unknown command");
                }
            }
        } catch (IOException e) { gui.log(cid() + " Session error: " + e.getMessage()); }
        finally {
            try { socket.close(); } catch (IOException ignored) {}
            gui.removeClient(socket);
        }
    }

    // ── Commands ──────────────────────────────────────────────────────────────

    private void cmdLogin(String tag, String args) {
        if (state != State.NOT_AUTHENTICATED) { send(tag + " BAD Already authenticated"); return; }
        String[] p = args.split(" ", 2);
        if (p.length < 2) { send(tag + " BAD Syntax: LOGIN user password"); return; }
        String user = p[0].replace("\"", "");
        String cred = p[1].replace("\"", "");
        if (!authenticate(user, cred)) {
            gui.log(cid() + " Auth failed: " + user);
            send(tag + " NO [AUTHENTICATIONFAILED] Invalid credentials");
            return;
        }
        username = user; state = State.AUTHENTICATED;
        gui.log(cid() + " Authenticated: " + username);
        send(tag + " OK LOGIN completed");
    }

    private void cmdSelect(String tag, String mailbox) {
        if (state == State.NOT_AUTHENTICATED) { send(tag + " NO Not authenticated"); return; }
        mailbox = mailbox.replace("\"", "").trim();
        if (!mailbox.equalsIgnoreCase("INBOX")) {
            send(tag + " NO [NONEXISTENT] Mailbox not found"); return;
        }
        loadMailbox(); state = State.SELECTED;
        send("* " + messages.size() + " EXISTS");
        send("* 0 RECENT");
        send("* OK [UNSEEN " + firstUnseen() + "] First unseen");
        send("* FLAGS (\\Seen \\Deleted \\Answered \\Flagged \\Draft)");
        send("* OK [PERMANENTFLAGS (\\Seen \\Deleted)] Permanent flags");
        send(tag + " OK [READ-WRITE] SELECT completed");
        gui.log(cid() + " SELECT INBOX — " + messages.size() + " messages");
    }

    private void cmdExamine(String tag, String mailbox) {
        if (state == State.NOT_AUTHENTICATED) { send(tag + " NO Not authenticated"); return; }
        loadMailbox(); state = State.SELECTED;
        send("* " + messages.size() + " EXISTS");
        send("* FLAGS (\\Seen \\Deleted)");
        send(tag + " OK [READ-ONLY] EXAMINE completed");
    }

    private void cmdFetch(String tag, String args) {
        if (state != State.SELECTED) { send(tag + " BAD No mailbox selected"); return; }

        int spaceIdx = args.indexOf(' ');
        if (spaceIdx < 0) { send(tag + " BAD Syntax error"); return; }
        String seqPart   = args.substring(0, spaceIdx).trim();
        String itemsPart = args.substring(spaceIdx + 1).trim();
        String itemsUp   = itemsPart.toUpperCase();

        List<Integer> seqs = parseSeqSet(seqPart);

        for (int seq : seqs) {
            if (seq < 1 || seq > messages.size()) continue;
            MailMsg m       = messages.get(seq - 1);
            boolean wasSeen = seenSeqs.contains(seq);
            StringBuilder resp = new StringBuilder("* " + seq + " FETCH (");

            // FLAGS
            if (itemsUp.contains("FLAGS"))
                resp.append("FLAGS (").append(buildFlags(seq)).append(") ");

            // Full message
            if (itemsUp.contains("BODY[]") || itemsUp.contains("RFC822")) {
                String raw = fmtFull(m);
                resp.append("BODY[] {").append(raw.length()).append("}\r\n").append(raw);
                if (!wasSeen) {
                    seenSeqs.add(seq); markSeen(m.id);
                    send("* " + seq + " FETCH (FLAGS (" + buildFlags(seq) + "))");
                }
            }

            // BODY[HEADER] / BODY.PEEK[HEADER]
            if (itemsUp.contains("BODY[HEADER]") || itemsUp.contains("BODY.PEEK[HEADER]")) {
                String hdr = "From: " + m.sender + "\r\nSubject: " + m.subject
                           + "\r\nDate: " + m.date + "\r\n\r\n";
                resp.append("BODY[HEADER] {").append(hdr.length()).append("}\r\n").append(hdr);
            }

            // BODY[HEADER.FIELDS (...)] / BODY.PEEK[HEADER.FIELDS (...)]
            if (itemsUp.contains("BODY[HEADER.FIELDS") || itemsUp.contains("BODY.PEEK[HEADER.FIELDS")) {
                // Extract field names between the inner parentheses
                int lp = itemsPart.indexOf('(');
                int rp = itemsPart.lastIndexOf(')');
                String fieldList = (lp >= 0 && rp > lp)
                    ? itemsPart.substring(lp + 1, rp).toUpperCase() : "";

                StringBuilder hdr = new StringBuilder();
                if (fieldList.contains("FROM"))    hdr.append("From: ").append(m.sender).append("\r\n");
                if (fieldList.contains("TO"))      hdr.append("To: ").append(m.recipient).append("\r\n");
                if (fieldList.contains("SUBJECT")) hdr.append("Subject: ").append(m.subject).append("\r\n");
                if (fieldList.contains("DATE"))    hdr.append("Date: ").append(m.date).append("\r\n");
                hdr.append("\r\n");

                resp.append("BODY[HEADER.FIELDS (").append(fieldList).append(")] {")
                    .append(hdr.length()).append("}\r\n").append(hdr);
            }

            // BODY[TEXT]
            if (itemsUp.contains("BODY[TEXT]"))
                resp.append("BODY[TEXT] {").append(m.content.length()).append("}\r\n").append(m.content);

            // RFC822.SIZE
            if (itemsUp.contains("RFC822.SIZE"))
                resp.append("RFC822.SIZE ").append(fmtFull(m).length()).append(" ");

            // ENVELOPE
            if (itemsUp.contains("ENVELOPE"))
                resp.append("ENVELOPE (\"").append(m.date).append("\" \"").append(m.subject)
                    .append("\" ((NIL NIL \"").append(m.sender)
                    .append("\" NIL)) NIL NIL NIL NIL NIL NIL) ");

            // INTERNALDATE
            if (itemsUp.contains("INTERNALDATE"))
                resp.append("INTERNALDATE \"").append(m.date).append("\" ");

            resp.append(")");
            send(resp.toString().trim());
            gui.log(cid() + " FETCH seq#" + seq + " — " + m.subject);
        }
        send(tag + " OK FETCH completed");
    }

    private void cmdStore(String tag, String args) {
        if (state != State.SELECTED) { send(tag + " BAD No mailbox selected"); return; }
        String[] p = args.split(" ", 3);
        if (p.length < 3) { send(tag + " BAD Syntax error"); return; }
        List<Integer> seqs  = parseSeqSet(p[0]);
        String action = p[1].toUpperCase();
        String flags  = p[2].toUpperCase();
        for (int seq : seqs) {
            if (seq < 1 || seq > messages.size()) continue;
            if (flags.contains("\\DELETED")) {
                if (action.startsWith("+")) deletedSeqs.add(seq);
                else if (action.startsWith("-")) deletedSeqs.remove(seq);
            }
            if (flags.contains("\\SEEN")) {
                if (action.startsWith("+")) { seenSeqs.add(seq); markSeen(messages.get(seq-1).id); }
                else if (action.startsWith("-")) seenSeqs.remove(seq);
            }
            if (!action.contains(".SILENT"))
                send("* " + seq + " FETCH (FLAGS (" + buildFlags(seq) + "))");
        }
        send(tag + " OK STORE completed");
    }

    private void cmdSearch(String tag, String args) {
        if (state != State.SELECTED) { send(tag + " BAD No mailbox selected"); return; }
        StringBuilder result = new StringBuilder("* SEARCH");
        String upper = args.toUpperCase();
        for (int i = 0; i < messages.size(); i++) {
            MailMsg m = messages.get(i); int seq = i + 1; boolean match = false;
            if      (upper.equals("ALL"))    match = true;
            else if (upper.equals("UNSEEN")) match = !seenSeqs.contains(seq);
            else if (upper.equals("SEEN"))   match =  seenSeqs.contains(seq);
            else if (upper.startsWith("SUBJECT")) {
                String kw = args.replaceFirst("(?i)SUBJECT\\s+", "").replace("\"", "");
                match = m.subject.toLowerCase().contains(kw.toLowerCase());
            } else if (upper.startsWith("FROM")) {
                String kw = args.replaceFirst("(?i)FROM\\s+", "").replace("\"", "");
                match = m.sender.toLowerCase().contains(kw.toLowerCase());
            } else if (upper.startsWith("TEXT")) {
                String kw = args.replaceFirst("(?i)TEXT\\s+", "").replace("\"", "");
                match = m.content.toLowerCase().contains(kw.toLowerCase())
                     || m.subject.toLowerCase().contains(kw.toLowerCase());
            } else match = true;
            if (match) result.append(" ").append(seq);
        }
        send(result.toString());
        send(tag + " OK SEARCH completed");
    }

    private void cmdExpunge(String tag) {
        if (state != State.SELECTED) { send(tag + " BAD No mailbox selected"); return; }
        List<Integer> sorted = new ArrayList<>(deletedSeqs);
        Collections.sort(sorted, Collections.reverseOrder());
        for (int seq : sorted) {
            if (seq >= 1 && seq <= messages.size()) {
                MailMsg m = messages.get(seq - 1);
                deleteEmail(m.id); messages.remove(seq - 1);
                send("* " + seq + " EXPUNGE");
                gui.log(cid() + " EXPUNGE id=" + m.id + " — " + m.subject);
            }
        }
        deletedSeqs.clear();
        send(tag + " OK EXPUNGE completed");
    }

    private void cmdClose(String tag) {
        if (state == State.SELECTED) {
            List<Integer> sorted = new ArrayList<>(deletedSeqs);
            Collections.sort(sorted, Collections.reverseOrder());
            for (int seq : sorted) {
                if (seq >= 1 && seq <= messages.size()) {
                    deleteEmail(messages.get(seq - 1).id); messages.remove(seq - 1);
                }
            }
            deletedSeqs.clear(); state = State.AUTHENTICATED;
        }
        send(tag + " OK CLOSE completed");
    }

    private void cmdLogout(String tag) {
        state = State.LOGOUT;
        send("* BYE IMAP4rev1 Server logging out");
        send(tag + " OK LOGOUT completed");
        gui.log(cid() + " Disconnected: " + username);
        try { socket.close(); } catch (IOException ignored) {}
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private void send(String msg) { gui.log(cid() + " S: " + msg); out.println(msg); }

    private String fmtFull(MailMsg m) {
        return "From: " + m.sender + "\r\nSubject: " + m.subject
             + "\r\nDate: " + m.date + "\r\n\r\n" + m.content;
    }

    private String buildFlags(int seq) {
        List<String> f = new ArrayList<>();
        if (seenSeqs.contains(seq))    f.add("\\Seen");
        if (deletedSeqs.contains(seq)) f.add("\\Deleted");
        return String.join(" ", f);
    }

    private int firstUnseen() {
        for (int i = 1; i <= messages.size(); i++) if (!seenSeqs.contains(i)) return i;
        return messages.size();
    }

    private List<Integer> parseSeqSet(String spec) {
        List<Integer> r = new ArrayList<>();
        for (String part : spec.split(",")) {
            part = part.trim();
            if (part.contains(":")) {
                String[] rng = part.split(":");
                int lo = rng[0].equals("*") ? messages.size() : safeInt(rng[0]);
                int hi = rng[1].equals("*") ? messages.size() : safeInt(rng[1]);
                for (int i = Math.min(lo, hi); i <= Math.max(lo, hi); i++) r.add(i);
            } else {
                r.add(part.equals("*") ? messages.size() : safeInt(part));
            }
        }
        return r;
    }

    private int safeInt(String s) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return -1; }
    }

    // ── MailMsg ───────────────────────────────────────────────────────────────

    static class MailMsg {
        int    id;
        String sender, subject, content, recipient;
        java.sql.Timestamp date;

        MailMsg(int id, String sender, String subject, String content,
                java.sql.Timestamp date) {
            this.id = id; this.sender = sender; this.subject = subject;
            this.content = content; this.date = date;
            this.recipient = "";
        }
    }
}