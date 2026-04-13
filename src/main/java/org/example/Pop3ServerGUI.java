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
 * POP3 Server GUI – wraps the MySQL-backed Pop3Session logic.
 */
public class Pop3ServerGUI {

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

    private static final int PORT = 110;

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new Pop3ServerGUI().createGUI());
    }

    private void createGUI() {
        frame = new JFrame("POP3 Server — Administration");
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
        logArea.setCaretColor(new Color(0, 150, 255));
        logArea.setMargin(new Insets(8, 10, 8, 10));

        JScrollPane scroll = new JScrollPane(logArea);
        scroll.setBorder(BorderFactory.createEmptyBorder());

        JPanel statusBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 3));
        statusBar.setBackground(new Color(20, 22, 32));
        statusBar.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, new Color(40, 45, 65)));
        JLabel portLabel = new JLabel("POP3  Port:" + PORT + "   MySQL:mailserver   Logs:logs/pop3_events.log");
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
        log("POP3 GUI prêt. Cliquez sur Démarrer.");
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
        String full = "[" + time + "] [POP3] " + message;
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
        statusLabel.setForeground(new Color(0, 150, 255));

        try {
            new File("logs").mkdirs();
            logFile = new PrintWriter(new FileWriter("logs/pop3_events.log", true), true);
        } catch (IOException e) { log("Impossible de créer le fichier log: " + e.getMessage()); }

        new Thread(() -> {
            try {
                serverSocket = new ServerSocket(PORT);
                log("Serveur POP3 démarré sur le port " + PORT);
                while (running) {
                    try {
                        Socket client = serverSocket.accept();
                        addClient(client);
                        log("Connexion: " + client.getRemoteSocketAddress());
                        new GUIPop3Session(client, this).start();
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
        log("Serveur POP3 arrêté.");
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

// ── GUI-aware POP3 session (MySQL-backed, RFC 1939) ───────────────────────
class GUIPop3Session extends Thread {

    private final Socket socket;
    private final Pop3ServerGUI gui;
    private BufferedReader in;
    private PrintWriter out;

    private static final String DB_URL  = "jdbc:mysql://localhost:3306/mailserver";
    private static final String DB_USER = "root";
    private static final String DB_PASS = "";

    private enum State { AUTHORIZATION, TRANSACTION, UPDATE }
    private State state = State.AUTHORIZATION;

    private String username;
    private final List<EmailDTO> emails   = new ArrayList<>();
    private final List<Boolean>  deleted  = new ArrayList<>();

    GUIPop3Session(Socket s, Pop3ServerGUI g) { this.socket = s; this.gui = g; }

    private String cid() { return socket.getRemoteSocketAddress().toString(); }
    private Connection conn() throws SQLException {
        return DriverManager.getConnection(DB_URL, DB_USER, DB_PASS);
    }

    private boolean authenticate(String user, String pass) {
        try (Connection c = conn();
             PreparedStatement ps = c.prepareStatement(
                 "SELECT password_hash FROM users WHERE username=? AND status=TRUE")) {
            ps.setString(1, user);
            ResultSet rs = ps.executeQuery();
            if (rs.next()) return pass.equals(rs.getString("password_hash"));
        } catch (SQLException e) { gui.log(cid() + " Auth DB error: " + e.getMessage()); }
        return false;
    }

    private void loadEmails() {
        emails.clear(); deleted.clear();
        try (Connection c = conn();
             PreparedStatement ps = c.prepareStatement(
                 "SELECT id,sender,subject,content,date_sent FROM emails " +
                 "WHERE recipient=? ORDER BY date_sent ASC")) {
            ps.setString(1, username);
            ResultSet rs = ps.executeQuery();
            while (rs.next()) {
                emails.add(new EmailDTO(rs.getInt("id"), rs.getString("sender"),
                    rs.getString("subject"), rs.getString("content"), rs.getTimestamp("date_sent")));
                deleted.add(false);
            }
        } catch (SQLException e) { gui.log(cid() + " Load emails error: " + e.getMessage()); }
    }

    private void deleteEmail(int id) {
        try (Connection c = conn();
             PreparedStatement ps = c.prepareStatement("DELETE FROM emails WHERE id=?")) {
            ps.setInt(1, id); ps.executeUpdate();
        } catch (SQLException e) { gui.log(cid() + " Delete error: " + e.getMessage()); }
    }

    @Override
    public void run() {
        try {
            in  = new BufferedReader(new java.io.InputStreamReader(socket.getInputStream()));
            out = new PrintWriter(socket.getOutputStream(), true);
            send("+OK POP3 server ready");
            String line;
            while ((line = in.readLine()) != null) {
                gui.log(cid() + " C: " + line);
                String[] p = line.split(" ", 2);
                String cmd = p[0].toUpperCase();
                String arg = p.length > 1 ? p[1].trim() : "";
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
                    case "NOOP": send("+OK");  break;
                    case "QUIT": cmdQuit(); return;
                    default: send("-ERR Unknown command");
                }
            }
        } catch (IOException e) { gui.log(cid() + " Déconnecté: " + e.getMessage()); }
        finally {
            try { socket.close(); } catch (IOException ignored) {}
            gui.removeClient(socket);
        }
    }

    private void cmdUser(String arg) {
        if (state != State.AUTHORIZATION) { send("-ERR Already authenticated"); return; }
        if (arg.isEmpty()) { send("-ERR Missing username"); return; }
        username = arg; send("+OK User accepted");
    }
    private void cmdPass(String arg) {
        if (username == null) { send("-ERR Send USER first"); return; }
        if (!authenticate(username, arg)) {
            gui.log(cid() + " Échec auth pour: " + username);
            username = null; send("-ERR Authentication failed"); return;
        }
        loadEmails(); state = State.TRANSACTION;
        gui.log(cid() + " Authentifié: " + username + " (" + emails.size() + " messages)");
        send("+OK Mailbox locked, " + emails.size() + " messages (" + totalOctets() + " octets)");
    }
    private void cmdStat() {
        if (state != State.TRANSACTION) { send("-ERR Not in TRANSACTION state"); return; }
        send("+OK " + countActive() + " " + activeOctets());
    }
    private void cmdList(String arg) {
        if (state != State.TRANSACTION) { send("-ERR Not in TRANSACTION state"); return; }
        if (!arg.isEmpty()) {
            try {
                int idx = Integer.parseInt(arg) - 1;
                if (idx < 0 || idx >= emails.size() || deleted.get(idx)) { send("-ERR No such message"); return; }
                send("+OK " + (idx+1) + " " + fmt(emails.get(idx)).length());
            } catch (NumberFormatException e) { send("-ERR Invalid number"); }
        } else {
            send("+OK " + countActive() + " messages (" + activeOctets() + " octets)");
            for (int i = 0; i < emails.size(); i++)
                if (!deleted.get(i)) out.println((i+1) + " " + fmt(emails.get(i)).length());
            out.println(".");
        }
    }
    private void cmdRetr(String arg) {
        if (state != State.TRANSACTION) { send("-ERR Not in TRANSACTION state"); return; }
        try {
            int idx = Integer.parseInt(arg) - 1;
            if (idx < 0 || idx >= emails.size() || deleted.get(idx)) { send("-ERR No such message"); return; }
            String raw = fmt(emails.get(idx));
            send("+OK " + raw.length() + " octets");
            for (String l : raw.split("\r\n", -1))
                out.println(l.startsWith(".") ? "." + l : l);
            out.println(".");
            gui.log(cid() + " RETR msg#" + (idx+1) + " — " + emails.get(idx).subject);
        } catch (NumberFormatException e) { send("-ERR Invalid number"); }
    }
    private void cmdDele(String arg) {
        if (state != State.TRANSACTION) { send("-ERR Not in TRANSACTION state"); return; }
        try {
            int idx = Integer.parseInt(arg) - 1;
            if (idx < 0 || idx >= emails.size()) { send("-ERR No such message"); return; }
            if (deleted.get(idx)) { send("-ERR Already deleted"); return; }
            deleted.set(idx, true); send("+OK Message " + (idx+1) + " marked for deletion");
            gui.log(cid() + " DELE msg#" + (idx+1));
        } catch (NumberFormatException e) { send("-ERR Invalid number"); }
    }
    private void cmdRset() {
        if (state != State.TRANSACTION) { send("-ERR Not in TRANSACTION state"); return; }
        for (int i = 0; i < deleted.size(); i++) deleted.set(i, false);
        send("+OK Deletion marks cleared");
    }
    private void cmdTop(String arg) {
        if (state != State.TRANSACTION) { send("-ERR Not in TRANSACTION state"); return; }
        String[] p = arg.split(" ");
        if (p.length < 2) { send("-ERR Syntax: TOP msg n"); return; }
        try {
            int idx = Integer.parseInt(p[0]) - 1, lines = Integer.parseInt(p[1]);
            if (idx < 0 || idx >= emails.size() || deleted.get(idx)) { send("-ERR No such message"); return; }
            EmailDTO e = emails.get(idx);
            send("+OK");
            out.println("From: " + e.sender); out.println("Subject: " + e.subject);
            out.println("Date: " + e.date); out.println();
            String[] bl = e.content.split("\r\n|\n");
            for (int i = 0; i < Math.min(lines, bl.length); i++) out.println(bl[i]);
            out.println(".");
        } catch (NumberFormatException e) { send("-ERR Invalid arguments"); }
    }
    private void cmdUidl(String arg) {
        if (state != State.TRANSACTION) { send("-ERR Not in TRANSACTION state"); return; }
        if (!arg.isEmpty()) {
            try {
                int idx = Integer.parseInt(arg) - 1;
                if (idx < 0 || idx >= emails.size() || deleted.get(idx)) { send("-ERR No such message"); return; }
                send("+OK " + (idx+1) + " " + emails.get(idx).id);
            } catch (NumberFormatException e) { send("-ERR Invalid number"); }
        } else {
            send("+OK");
            for (int i = 0; i < emails.size(); i++)
                if (!deleted.get(i)) out.println((i+1) + " " + emails.get(i).id);
            out.println(".");
        }
    }
    private void cmdQuit() {
        if (state == State.TRANSACTION) {
            for (int i = 0; i < emails.size(); i++) {
                if (deleted.get(i)) {
                    deleteEmail(emails.get(i).id);
                    gui.log(cid() + " Supprimé email id=" + emails.get(i).id);
                }
            }
        }
        send("+OK POP3 server signing off");
        try { socket.close(); } catch (IOException ignored) {}
    }

    private void send(String msg) { gui.log(cid() + " S: " + msg); out.println(msg); }
    private String fmt(EmailDTO e) {
        return "From: " + e.sender + "\r\nSubject: " + e.subject + "\r\nDate: " + e.date + "\r\n\r\n" + e.content;
    }
    private long totalOctets()  { return emails.stream().mapToLong(e -> fmt(e).length()).sum(); }
    private long activeOctets() { long s=0; for(int i=0;i<emails.size();i++) if(!deleted.get(i)) s+=fmt(emails.get(i)).length(); return s; }
    private long countActive()  { return deleted.stream().filter(d -> !d).count(); }

    static class EmailDTO {
        int id; String sender, subject, content; Timestamp date;
        EmailDTO(int id, String sender, String subject, String content, Timestamp date) {
            this.id=id; this.sender=sender; this.subject=subject; this.content=content; this.date=date;
        }
    }
}
