package org.example;
import javax.swing.*;
import javax.swing.border.*;
import java.awt.*;
import java.awt.event.*;
import java.io.*;
import java.net.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.List;

/**
 * SMTP Server GUI – wraps the MySQL-backed SmtpServer logic.
 * Usage:
 *   java org.example.SmtpServerGUI        → uses default port 25
 *   java org.example.SmtpServerGUI 2501   → uses port 2501
 */
public class SmtpServerGUI {
    private JFrame      frame;
    private JTextArea   logArea;
    private JButton     startButton, stopButton, clearButton;
    private JLabel      clientLabel, statusLabel;
    private ServerSocket serverSocket;
    private boolean     running    = false;
    private int         clientCount = 0;
    private int         totalSessions = 0;
    private final List<Socket> clients = Collections.synchronizedList(new ArrayList<>());
    private PrintWriter logFile;

    private static final int DEFAULT_PORT = 25;
    private final int port; // resolved at construction time

    // ── Entry point ───────────────────────────────────────────────────────
    public static void main(String[] args) {
        int resolvedPort = DEFAULT_PORT;
        if (args.length > 0) {
            try {
                resolvedPort = Integer.parseInt(args[0].trim());
                if (resolvedPort < 1 || resolvedPort > 65535) {
                    System.err.println("Port out of range (1-65535): " + args[0] + " — using default " + DEFAULT_PORT);
                    resolvedPort = DEFAULT_PORT;
                }
            } catch (NumberFormatException e) {
                System.err.println("Invalid port argument: " + args[0] + " — using default " + DEFAULT_PORT);
            }
        }
        final int finalPort = resolvedPort;
        SwingUtilities.invokeLater(() -> new SmtpServerGUI(finalPort).createGUI());
    }

    public SmtpServerGUI(int port) {
        this.port = port;
    }

    // ── GUI construction ──────────────────────────────────────────────────
    private void createGUI() {
        frame = new JFrame("SMTP Server — Administration  [Port " + port + "]");
        frame.setSize(860, 560);
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.setLayout(new BorderLayout(0, 0));
        applyDarkTheme();

        // Top bar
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

        // Log area
        logArea = new JTextArea();
        logArea.setEditable(false);
        logArea.setFont(new Font("JetBrains Mono", Font.PLAIN, 12));
        logArea.setBackground(new Color(10, 12, 18));
        logArea.setForeground(new Color(180, 195, 220));
        logArea.setCaretColor(new Color(0, 212, 170));
        logArea.setMargin(new Insets(8, 10, 8, 10));

        JScrollPane scroll = new JScrollPane(logArea);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getVerticalScrollBar().setBackground(new Color(20, 22, 32));

        // Status bar
        JPanel statusBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 3));
        statusBar.setBackground(new Color(20, 22, 32));
        statusBar.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, new Color(40, 45, 65)));

        JLabel portLabel = new JLabel(
            "SMTP  Port:" + port + "   MySQL:mailserver   Logs:logs/smtp_events.log"
        );
        portLabel.setForeground(new Color(70, 85, 120));
        portLabel.setFont(new Font("Monospaced", Font.PLAIN, 11));
        statusBar.add(portLabel);

        frame.add(top, BorderLayout.NORTH);
        frame.add(scroll, BorderLayout.CENTER);
        frame.add(statusBar, BorderLayout.SOUTH);

        startButton.addActionListener(e -> startServer());
        stopButton.addActionListener(e -> stopServer());
        clearButton.addActionListener(e -> logArea.setText(""));

        frame.setVisible(true);
        log("SMTP GUI prêt sur le port " + port + ". Cliquez sur Démarrer.");
    }

    private void applyDarkTheme() {
        frame.getContentPane().setBackground(new Color(10, 12, 18));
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

    // ── Logging ───────────────────────────────────────────────────────────
    public void log(String message) {
        String time = new SimpleDateFormat("HH:mm:ss").format(new Date());
        String full = "[" + time + "] [SMTP] " + message;
        SwingUtilities.invokeLater(() -> {
            logArea.append(full + "\n");
            logArea.setCaretPosition(logArea.getDocument().getLength());
        });
        if (logFile != null) logFile.println(full);
    }

    // ── Server lifecycle ──────────────────────────────────────────────────
    private void startServer() {
        if (running) return;

        // Init MySQL driver
        try { Class.forName("com.mysql.cj.jdbc.Driver"); }
        catch (ClassNotFoundException e) {
            log("ERREUR: Driver MySQL introuvable: " + e.getMessage());
            return;
        }

        running = true;
        startButton.setEnabled(false);
        stopButton.setEnabled(true);
        statusLabel.setText("●  Actif");
        statusLabel.setForeground(new Color(0, 212, 170));

        // Open log file
        try {
            new File("logs").mkdirs();
            logFile = new PrintWriter(new FileWriter("logs/smtp_events.log", true), true);
        } catch (IOException e) {
            log("Impossible de créer le fichier log: " + e.getMessage());
        }

        new Thread(() -> {
            try {
                serverSocket = new ServerSocket(port);
                log("Serveur SMTP démarré sur le port " + port);
                while (running) {
                    try {
                        Socket client = serverSocket.accept();
                        addClient(client);
                        log("Connexion entrante: " + client.getRemoteSocketAddress());
                        new GUISmtpSession(client, this).start();
                    } catch (SocketException e) { if (!running) break; }
                }
            } catch (IOException e) { log("Erreur serveur: " + e.getMessage()); }
        }).start();
    }

    private void stopServer() {
        running = false;
        log("Arrêt du serveur en cours...");
        try {
            if (serverSocket != null && !serverSocket.isClosed()) serverSocket.close();
            synchronized (clients) {
                for (Socket c : clients) try { c.close(); } catch (IOException ignored) {}
                clients.clear();
            }
            clientCount = 0;
            updateClientLabel();
        } catch (IOException e) { log("Erreur lors de l'arrêt: " + e.getMessage()); }

        startButton.setEnabled(true);
        stopButton.setEnabled(false);
        statusLabel.setText("●  Arrêté");
        statusLabel.setForeground(new Color(200, 60, 60));
        log("Serveur SMTP arrêté.");
        if (logFile != null) { logFile.close(); logFile = null; }
    }

    public void addClient(Socket c) {
        clients.add(c); clientCount++; totalSessions++;
        updateClientLabel();
    }

    public void removeClient(Socket c) {
        clients.remove(c); clientCount = Math.max(0, clientCount - 1);
        updateClientLabel();
    }

    private void updateClientLabel() {
        SwingUtilities.invokeLater(() ->
            clientLabel.setText("  Clients: " + clientCount + "   Sessions: " + totalSessions));
    }

    public boolean isRunning() { return running; }
}

// ── GUI-aware SMTP session ────────────────────────────────────────────────
class GUISmtpSession extends Thread {
    private final Socket socket;
    private final SmtpServerGUI gui;
    private BufferedReader in;
    private PrintWriter out;

    private enum State { CONNECTED, GREETED, MAIL, RCPT, DATA }
    private State state = State.CONNECTED;
    private String sender;
    private final List<String> recipients = new ArrayList<>();
    private String subject  = "(no subject)";
    private final StringBuilder dataBuffer = new StringBuilder();
    private boolean inHeaders = true;

    private static final String DB_URL  = "jdbc:mysql://localhost:3306/mailserver";
    private static final String DB_USER = "root";
    private static final String DB_PASS = "";

    GUISmtpSession(Socket s, SmtpServerGUI g) { this.socket = s; this.gui = g; }

    private String cid() { return socket.getRemoteSocketAddress().toString(); }

    private java.sql.Connection conn() throws java.sql.SQLException {
        return java.sql.DriverManager.getConnection(DB_URL, DB_USER, DB_PASS);
    }

    private boolean userExists(String email) {
        try (java.sql.Connection c = conn();
             java.sql.PreparedStatement ps = c.prepareStatement(
                 "SELECT id FROM users WHERE username=? AND status=TRUE")) {
            ps.setString(1, email);
            return ps.executeQuery().next();
        } catch (java.sql.SQLException e) {
            gui.log("DB userExists error: " + e.getMessage());
            return false;
        }
    }

    private void storeEmail(String body) {
        java.time.LocalDateTime now = java.time.LocalDateTime.now();
        for (String rcpt : recipients) {
            try (java.sql.Connection c = conn();
                 java.sql.PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO emails(sender,recipient,subject,content,date_sent,read_status) VALUES(?,?,?,?,?,?)")) {
                ps.setString(1, sender);
                ps.setString(2, rcpt);
                ps.setString(3, subject);
                ps.setString(4, body);
                ps.setTimestamp(5, java.sql.Timestamp.valueOf(now));
                ps.setBoolean(6, false);
                ps.executeUpdate();
                gui.log(cid() + " → Email stocké pour " + rcpt + " | Objet: " + subject);
            } catch (java.sql.SQLException e) { gui.log("Erreur stockage: " + e.getMessage()); }
        }
    }

    @Override
    public void run() {
        try {
            in  = new BufferedReader(new java.io.InputStreamReader(socket.getInputStream()));
            out = new PrintWriter(socket.getOutputStream(), true);
            send("220 smtp.example.com ESMTP Ready");
            String line;
            while ((line = in.readLine()) != null) {
                gui.log(cid() + " C: " + line);
                if (state == State.DATA) {
                    if (line.equals(".")) {
                        storeEmail(dataBuffer.toString());
                        dataBuffer.setLength(0); recipients.clear();
                        sender = null; subject = "(no subject)"; inHeaders = true;
                        state = State.GREETED;
                        send("250 2.0.0 OK Message queued");
                    } else {
                        String s = line.startsWith("..") ? line.substring(1) : line;
                        if (inHeaders) {
                            if (s.isEmpty()) inHeaders = false;
                            else if (s.toLowerCase().startsWith("subject:"))
                                subject = s.substring(8).trim();
                        } else { dataBuffer.append(s).append("\r\n"); }
                    }
                    continue;
                }
                String upper = line.split(" ", 2)[0].toUpperCase();
                String arg   = line.contains(" ") ? line.substring(line.indexOf(' ') + 1).trim() : "";
                switch (upper) {
                    case "EHLO": handleEhlo(arg); break;
                    case "HELO": send("250 smtp.example.com Hello " + arg); state = State.GREETED; break;
                    case "MAIL": handleMail(arg); break;
                    case "RCPT": handleRcpt(arg); break;
                    case "DATA": handleData();    break;
                    case "RSET":
                        sender = null; recipients.clear();
                        state = State.GREETED;
                        send("250 2.0.0 Reset OK");
                        break;
                    case "NOOP": send("250 2.0.0 OK"); break;
                    case "QUIT": send("221 2.0.0 Bye"); socket.close(); return;
                    default:     send("500 5.5.1 Command not recognized");
                }
            }
        } catch (Exception e) { gui.log(cid() + " Session error: " + e.getMessage()); }
        finally {
            try { socket.close(); } catch (java.io.IOException ignored) {}
            gui.removeClient(socket);
        }
    }

    private void handleEhlo(String domain) {
        state = State.GREETED; recipients.clear(); sender = null;
        send("250-smtp.example.com Hello " + domain);
        send("250-SIZE 10240000");
        send("250 8BITMIME");
    }

    private void handleMail(String arg) {
        if (state != State.GREETED) { send("503 5.5.1 Send EHLO first"); return; }
        String email = extractEmail(arg.toUpperCase().startsWith("FROM:") ? arg.substring(5) : arg);
        if (email == null) { send("501 5.5.4 Syntax: MAIL FROM:<address>"); return; }
        if (!userExists(email)) { send("550 5.7.1 Sender not found"); return; }
        sender = email; state = State.MAIL;
        send("250 2.1.0 Sender OK");
        gui.log(cid() + " MAIL FROM: " + email);
    }

    private void handleRcpt(String arg) {
        if (state != State.MAIL && state != State.RCPT) { send("503 5.5.1 Send MAIL FROM first"); return; }
        String email = extractEmail(arg.toUpperCase().startsWith("TO:") ? arg.substring(3) : arg);
        if (email == null || !userExists(email)) { send("550 5.1.1 User unknown"); return; }
        recipients.add(email); state = State.RCPT;
        send("250 2.1.5 Recipient OK");
        gui.log(cid() + " RCPT TO: " + email);
    }

    private void handleData() {
        if (state != State.RCPT) { send("503 5.5.1 Need RCPT first"); return; }
        state = State.DATA;
        send("354 End data with <CR LF>.<CR LF>");
    }

    private void send(String msg) { gui.log(cid() + " S: " + msg); out.println(msg); }

    private String extractEmail(String input) {
        input = input.replaceAll("[<>\\s]", "");
        return input.contains("@") ? input : null;
    }
}