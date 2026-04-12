package org.example;

import javax.swing.*;
import java.awt.*;
import java.io.*;
import java.net.*;
import java.sql.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.Date;
import java.util.List;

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

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new ImapServerGUI().createGUI());
    }

    private void createGUI() {
        frame = new JFrame("IMAP Server Administration");
        frame.setSize(800, 500);
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.setLayout(new BorderLayout());

        JPanel topPanel = new JPanel();
        startButton = new JButton("Start Server");
        stopButton = new JButton("Stop Server");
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
            eventLogFile = new PrintWriter(new FileWriter("logs/imap_events.log", true), true);
        } catch (IOException e) { log("Cannot create log file: " + e.getMessage()); }

        new Thread(() -> {
            try {
                serverSocket = new ServerSocket(143); // IMAP default port
                log("IMAP Server started on port 143");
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

    public void addClient(Socket c)    { clients.add(c);    clientCount++;                            updateClients(); }
    public void removeClient(Socket c) { clients.remove(c); clientCount = Math.max(0, clientCount-1); updateClients(); }
    private void updateClients() {
        SwingUtilities.invokeLater(() -> clientLabel.setText("Connected clients: " + clientCount));
    }
    public boolean isRunning() { return running; }
}

// ====================== IMAP SESSION GUI ======================
class ImapSessionGUI extends Thread {

    private final Socket socket;
    private final ImapServerGUI gui;
    private BufferedReader in;
    private PrintWriter out;

    private static final String DB_URL  = "jdbc:mysql://localhost:3306/maildb";
    private static final String DB_USER = "root";
    private static final String DB_PASS = "password";

    private boolean authenticated = false;
    private String username;

    public ImapSessionGUI(Socket socket, ImapServerGUI gui) {
        this.socket = socket;
        this.gui    = gui;
    }

    private String clientId() { return socket.getRemoteSocketAddress().toString(); }

    @Override
    public void run() {
        try {
            in  = new BufferedReader(new InputStreamReader(socket.getInputStream()));
            out = new PrintWriter(socket.getOutputStream(), true);
            send("* OK IMAP4rev1 Service Ready");

            String line;
            while (gui.isRunning() && (line = in.readLine()) != null) {
                gui.log(clientId() + " | C: " + line);
                handleCommand(line);
            }
        } catch (IOException e) {
            gui.log(clientId() + " disconnected");
        } finally {
            try { socket.close(); } catch (IOException ignored) {}
            gui.removeClient(socket);
        }
    }

    private void handleCommand(String line) {
        String[] parts = line.split(" ", 3);
        String tag = parts[0];
        String command = parts.length > 1 ? parts[1].toUpperCase() : "";
        String arg = parts.length > 2 ? parts[2] : "";

        switch (command) {
            case "LOGIN": handleLogin(tag, arg); break;
            case "LIST":  handleList(tag);       break;
            case "SELECT": handleSelect(tag, arg); break;
            case "LOGOUT": handleLogout(tag);     break;
            default: send(tag + " BAD Unknown command");
        }
    }

    private void handleLogin(String tag, String arg) {
        String[] creds = arg.split(" ");
        if (creds.length != 2) { send(tag + " BAD Invalid login"); return; }
        String user = creds[0];
        String pass = creds[1];

        try (Connection conn = DriverManager.getConnection(DB_URL, DB_USER, DB_PASS);
             PreparedStatement stmt = conn.prepareStatement("SELECT * FROM users WHERE username=? AND password=?")) {
            stmt.setString(1, user);
            stmt.setString(2, pass);
            ResultSet rs = stmt.executeQuery();
            if (rs.next()) {
                authenticated = true;
                username = user;
                send(tag + " OK LOGIN completed");
            } else {
                send(tag + " NO LOGIN failed");
            }
        } catch (SQLException e) {
            send(tag + " NO Database error: " + e.getMessage());
        }
    }

    private void handleList(String tag) {
        if (!authenticated) { send(tag + " NO Not authenticated"); return; }
        send("* LIST (\\Inbox) \"/\" INBOX");
        send(tag + " OK LIST completed");
    }

    private void handleSelect(String tag, String mailbox) {
        if (!authenticated) { send(tag + " NO Not authenticated"); return; }
        // For simplicity, just acknowledge mailbox selection
        send(tag + " OK [READ-WRITE] SELECT completed");
    }

    private void handleLogout(String tag) {
        send("* BYE IMAP4rev1 Server logging out");
        send(tag + " OK LOGOUT completed");
    }

    private void send(String msg) {
        out.println(msg);
        gui.log(clientId() + " | S: " + msg);
    }
}