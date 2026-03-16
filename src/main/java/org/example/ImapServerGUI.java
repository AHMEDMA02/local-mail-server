package org.example;

import javax.swing.*;
import java.awt.*;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.List;
import org.json.JSONObject;

public class ImapServerGUI {

    private JFrame frame;
    private JTextArea logArea;
    private JButton startButton, stopButton;
    private JLabel clientLabel;
    private ServerSocket serverSocket;
    private boolean running = false;
    private int clientCount = 0;
    private final List<Socket> clients = Collections.synchronizedList(new ArrayList<>());
    private PrintWriter eventLogFile;
    private static final int PORT = 1430;

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new ImapServerGUI().createGUI());
    }

    private void createGUI() {
        frame = new JFrame("IMAP Server Administration");
        frame.setSize(750, 500);
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.setLayout(new BorderLayout());

        JPanel topPanel = new JPanel();
        startButton = new JButton("Start Server");
        stopButton  = new JButton("Stop Server");
        stopButton.setEnabled(false);
        clientLabel = new JLabel("Connected clients: 0");
        topPanel.add(startButton);
        topPanel.add(stopButton);
        topPanel.add(clientLabel);

        logArea = new JTextArea();
        logArea.setEditable(false);
        logArea.setFont(new Font("Monospaced", Font.PLAIN, 12));

        frame.add(topPanel, BorderLayout.NORTH);
        frame.add(new JScrollPane(logArea), BorderLayout.CENTER);

        startButton.addActionListener(e -> startServer());
        stopButton.addActionListener(e -> stopServer());
        frame.setVisible(true);
    }

    public void log(String message) {
        String time = new SimpleDateFormat("HH:mm:ss").format(new Date());
        String full = "[" + time + "] " + message;
        SwingUtilities.invokeLater(() -> {
            logArea.append(full + "\n");
            logArea.setCaretPosition(logArea.getDocument().getLength());
        });
        if (eventLogFile != null) eventLogFile.println(full);
    }

    private void startServer() {
        if (running) return;
        running = true;
        startButton.setEnabled(false);
        stopButton.setEnabled(true);

        try {
            new File("logs").mkdirs();
            eventLogFile = new PrintWriter(new FileWriter("imap_events.log", true), true);
        } catch (IOException e) { log("Cannot create log file: " + e.getMessage()); }

        new Thread(() -> {
            try {
                serverSocket = new ServerSocket(PORT);
                log("IMAP Server started on port " + PORT);
                while (running) {
                    try {
                        Socket client = serverSocket.accept();
                        addClient(client);
                        log(client.getRemoteSocketAddress() + " connected");
                        new ImapSessionGUI(client, this).start();
                    } catch (SocketException e) { if (!running) break; }
                }
            } catch (IOException e) { log("Server error: " + e.getMessage()); }
        }).start();
    }

    private void stopServer() {
        running = false;
        log("Stopping server...");
        try {
            if (serverSocket != null && !serverSocket.isClosed()) serverSocket.close();
            synchronized (clients) {
                for (Socket c : clients) try { c.close(); } catch (IOException ignored) {}
                clients.clear();
            }
            clientCount = 0;
            updateClients();
            log("Server stopped");
            if (eventLogFile != null) eventLogFile.close();
        } catch (IOException e) { log("Error stopping: " + e.getMessage()); }
        startButton.setEnabled(true);
        stopButton.setEnabled(false);
    }

    public void addClient(Socket c)    { clients.add(c);    clientCount++;                           updateClients(); }
    public void removeClient(Socket c) { clients.remove(c); clientCount = Math.max(0, clientCount-1); updateClients(); }
    private void updateClients() {
        SwingUtilities.invokeLater(() -> clientLabel.setText("Connected clients: " + clientCount));
    }
    public boolean isRunning() { return running; }
}

// ====================== IMAP SESSION GUI ======================
class ImapSessionGUI extends Thread {

    enum State { NON_AUTHENTICATED, AUTHENTICATED, SELECTED, LOGOUT }

    private State state = State.NON_AUTHENTICATED;
    private final Socket socket;
    private BufferedReader in;
    private PrintWriter out;
    private final ImapServerGUI gui;
    private String username;
    private File mailboxDir;
    private List<File> messages = new ArrayList<>();
    private final Map<Integer, Boolean> seenFlags = new HashMap<>();

    private static final File TOKENS_FILE = new File("tokens.json");

    public ImapSessionGUI(Socket socket, ImapServerGUI gui) {
        this.socket = socket;
        this.gui = gui;
    }

    private String clientId() { return socket.getRemoteSocketAddress().toString(); }

    // ========== TOKEN VALIDATION ==========
    private String validateToken(String token) {
        try {
            if (!TOKENS_FILE.exists()) return null;
            String content = new String(Files.readAllBytes(TOKENS_FILE.toPath()));
            JSONObject json = new JSONObject(content);
            JSONObject tokens = json.getJSONObject("tokens");
            if (tokens.has(token)) return tokens.getString(token);
        } catch (Exception e) { gui.log("Token validation error: " + e.getMessage()); }
        return null;
    }

    @Override
    public void run() {
        try {
            in  = new BufferedReader(new InputStreamReader(socket.getInputStream()));
            out = new PrintWriter(socket.getOutputStream(), true);
            send("* OK IMAP4rev2 Service Ready");

            String line;
            while ((line = in.readLine()) != null) {
                gui.log(clientId() + " -> " + line);
                String[] parts = line.split(" ", 3);
                String tag     = parts[0];
                String command = parts.length > 1 ? parts[1].toUpperCase() : "";
                String args    = parts.length > 2 ? parts[2] : "";

                switch (command) {
                    case "LOGIN":  cmdLOGIN(tag, args);  break;
                    case "SELECT": cmdSELECT(tag, args); break;
                    case "FETCH":  cmdFETCH(tag, args);  break;
                    case "STORE":  cmdSTORE(tag, args);  break;
                    case "SEARCH": cmdSEARCH(tag, args); break;
                    case "LOGOUT": cmdLOGOUT(tag); return;
                    default: send(tag + " BAD Unknown command"); break;
                }
            }
        } catch (Exception e) {
            gui.log(clientId() + " session closed unexpectedly");
        } finally {
            try { socket.close(); } catch (IOException ignored) {}
            gui.removeClient(socket);
        }
    }

    private void send(String msg) {
        gui.log("Server -> " + msg);
        out.println(msg);
    }

    // ========== LOGIN: username + token ==========
    private void cmdLOGIN(String tag, String args) {
        if (state != State.NON_AUTHENTICATED) { send(tag + " BAD Already authenticated"); return; }
        String[] p = args.split(" ");
        if (p.length < 2) { send(tag + " BAD Usage: LOGIN <username> <token>"); return; }

        String user  = p[0];
        String token = p[1];

        String tokenOwner = validateToken(token);
        if (tokenOwner == null || !tokenOwner.equals(user)) {
            send(tag + " NO Authentication failed");
            return;
        }

        File dir = new File("mailserver/" + user);
        if (!dir.exists()) dir.mkdirs();

        username   = user;
        mailboxDir = dir;
        state      = State.AUTHENTICATED;
        send(tag + " OK LOGIN completed");
        gui.log(clientId() + " authenticated as " + user);
    }

    // ========== SELECT ==========
    private void cmdSELECT(String tag, String mailbox) {
        if (state != State.AUTHENTICATED) { send(tag + " BAD Command not allowed now"); return; }
        if (!mailbox.equalsIgnoreCase("INBOX")) { send(tag + " NO Mailbox does not exist"); return; }
        File[] files = mailboxDir.listFiles((d, name) -> name.endsWith(".txt"));
        messages = files != null ? Arrays.asList(files) : new ArrayList<>();
        seenFlags.clear();
        for (int i = 0; i < messages.size(); i++) seenFlags.put(i + 1, false);
        send("* " + messages.size() + " EXISTS");
        send("* FLAGS (\\Seen)");
        state = State.SELECTED;
        send(tag + " OK [READ-WRITE] SELECT completed");
    }

    // ========== FETCH ==========
    private void cmdFETCH(String tag, String args) throws Exception {
        if (state != State.SELECTED) { send(tag + " BAD Command not allowed now"); return; }
        int id = Integer.parseInt(args.split(" ")[0]);
        if (id < 1 || id > messages.size()) { send(tag + " NO Message not found"); return; }
        File mail = messages.get(id - 1);

        if (args.toUpperCase().contains("FLAGS")) {
            send("* " + id + " FETCH (FLAGS " + (seenFlags.get(id) ? "(\\Seen)" : "()") + ")");
        } else if (args.toUpperCase().contains("BODY[]")) {
            List<String> lines = Files.readAllLines(mail.toPath());
            send("* " + id + " FETCH (BODY[] {" + mail.length() + "}");
            for (String l : lines) send(l);
            send(")");
            seenFlags.put(id, true);
        }
        send(tag + " OK FETCH completed");
    }

    // ========== STORE ==========
    private void cmdSTORE(String tag, String args) {
        if (state != State.SELECTED) { send(tag + " BAD Command not allowed now"); return; }
        int id = Integer.parseInt(args.split(" ")[0]);
        seenFlags.put(id, true);
        send("* " + id + " FETCH (FLAGS (\\Seen))");
        send(tag + " OK STORE completed");
    }

    // ========== SEARCH ==========
    private void cmdSEARCH(String tag, String args) throws Exception {
        if (state != State.SELECTED) { send(tag + " BAD Command not allowed now"); return; }
        String keyword = args.replace("SUBJECT", "").replace("\"", "").trim();
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < messages.size(); i++) {
            String content = Files.readString(messages.get(i).toPath());
            if (content.contains(keyword)) result.append(i + 1).append(" ");
        }
        send("* SEARCH " + result.toString().trim());
        send(tag + " OK SEARCH completed");
    }

    // ========== LOGOUT ==========
    private void cmdLOGOUT(String tag) {
        send("* BYE IMAP4rev2 Server logging out");
        send(tag + " OK LOGOUT completed");
        state = State.LOGOUT;
    }
}