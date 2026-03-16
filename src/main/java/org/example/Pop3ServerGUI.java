package org.example;

import javax.swing.*;
import java.awt.*;
import java.io.*;
import java.net.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.List;
import org.json.JSONObject;

public class Pop3ServerGUI {

    private JFrame frame;
    private JTextArea logArea;
    private JButton startButton, stopButton;
    private JLabel clientLabel;
    private ServerSocket serverSocket;
    private boolean running = false;
    private int clientCount = 0;
    private final List<Socket> clients = Collections.synchronizedList(new ArrayList<>());
    private PrintWriter eventLogFile;
    private static final int PORT = 110;

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new Pop3ServerGUI().createGUI());
    }

    private void createGUI() {
        frame = new JFrame("POP3 Server Administration");
        frame.setSize(800, 500);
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
            eventLogFile = new PrintWriter(new FileWriter("logs/pop3_events.log", true), true);
        } catch (IOException e) { log("Cannot create log file: " + e.getMessage()); }

        new Thread(() -> {
            try {
                serverSocket = new ServerSocket(PORT);
                log("POP3 Server started on port " + PORT);
                while (running) {
                    try {
                        Socket client = serverSocket.accept();
                        addClient(client);
                        log(client.getRemoteSocketAddress() + " connected");
                        new Pop3SessionGUI(client, this).start();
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

// ====================== POP3 SESSION GUI ======================
class Pop3SessionGUI extends Thread {

    private final Socket socket;
    private final Pop3ServerGUI gui;
    private BufferedReader in;
    private PrintWriter out;

    private String username;
    private File userDir;
    private List<File> emails = new ArrayList<>();
    private boolean authenticated = false;
    private List<Boolean> deletionFlags = new ArrayList<>();

    private static final File TOKENS_FILE = new File("tokens.json");

    public Pop3SessionGUI(Socket socket, Pop3ServerGUI gui) {
        this.socket = socket;
        this.gui    = gui;
    }

    private String clientId() { return socket.getRemoteSocketAddress().toString(); }

    // ========== TOKEN VALIDATION ==========
    private String validateToken(String token) {
        try {
            if (!TOKENS_FILE.exists()) return null;
            String content = new String(java.nio.file.Files.readAllBytes(TOKENS_FILE.toPath()));
            JSONObject json   = new JSONObject(content);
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
            send("+OK POP3 server ready");

            String line;
            while ((line = in.readLine()) != null) {
                gui.log(clientId() + " | C: " + line);
                String[] parts  = line.split(" ", 2);
                String command  = parts[0].toUpperCase();
                String argument = parts.length > 1 ? parts[1] : "";

                switch (command) {
                    case "USER": handleUser(argument); break;
                    case "PASS": handlePass(argument); break;
                    case "STAT": handleStat();         break;
                    case "LIST": handleList();         break;
                    case "RETR": handleRetr(argument); break;
                    case "DELE": handleDele(argument); break;
                    case "RSET": handleRset();         break;
                    case "QUIT": handleQuit(); return;
                    default: send("-ERR Unknown command"); break;
                }
            }
            if (authenticated) gui.log(clientId() + " connection interrupted without QUIT.");
        } catch (IOException e) {
            gui.log(clientId() + " disconnected unexpectedly");
        } finally {
            try { socket.close(); } catch (IOException ignored) {}
            gui.removeClient(socket);
        }
    }

    private void send(String msg) {
        out.println(msg);
        gui.log(clientId() + " | S: " + msg);
    }

    // ========== USER ==========
    private void handleUser(String arg) {
        if (arg == null || arg.isEmpty()) { send("-ERR Missing username"); return; }
        username = arg;
        send("+OK User accepted, send token as PASS");
    }

    // ========== PASS: validate token ==========
    private void handlePass(String token) {
        if (username == null) { send("-ERR USER required first"); return; }

        String tokenOwner = validateToken(token);
        if (tokenOwner == null || !tokenOwner.equals(username)) {
            send("-ERR Authentication failed: invalid token");
            username = null; // reset for retry
            return;
        }

        userDir = new File("mailserver/" + username);
        if (!userDir.exists()) userDir.mkdirs();

        File[] files = userDir.listFiles();
        emails = files == null ? new ArrayList<>() : new ArrayList<>(Arrays.asList(files));
        deletionFlags = new ArrayList<>();
        for (int i = 0; i < emails.size(); i++) deletionFlags.add(false);

        authenticated = true;
        gui.log(clientId() + " authenticated as " + username);
        send("+OK Authenticated, " + emails.size() + " messages");
    }

    private void handleStat() {
        if (!authenticated) { send("-ERR Authentication required"); return; }
        long size = emails.stream().mapToLong(File::length).sum();
        send("+OK " + emails.size() + " " + size);
    }

    private void handleList() {
        if (!authenticated) { send("-ERR Authentication required"); return; }
        send("+OK " + emails.size() + " messages");
        for (int i = 0; i < emails.size(); i++)
            send((i + 1) + " " + emails.get(i).length());
        send(".");
    }

    private void handleRetr(String arg) {
        if (!authenticated) { send("-ERR Authentication required"); return; }
        try {
            int index = Integer.parseInt(arg) - 1;
            if (index < 0 || index >= emails.size()) { send("-ERR No such message"); return; }
            File emailFile = emails.get(index);
            send("+OK " + emailFile.length() + " octets");
            try (BufferedReader reader = new BufferedReader(new FileReader(emailFile))) {
                String line;
                while ((line = reader.readLine()) != null) send(line);
            }
            send(".");
        } catch (Exception e) { send("-ERR Invalid message number"); }
    }

    private void handleDele(String arg) {
        if (!authenticated) { send("-ERR Authentication required"); return; }
        try {
            int index = Integer.parseInt(arg.trim()) - 1;
            if (index < 0 || index >= emails.size()) { send("-ERR No such message"); return; }
            if (deletionFlags.get(index)) { send("-ERR Message already marked for deletion"); return; }
            deletionFlags.set(index, true);
            send("+OK Message marked for deletion");
        } catch (Exception e) { send("-ERR Invalid message number"); }
    }

    private void handleRset() {
        if (!authenticated) { send("-ERR Authentication required"); return; }
        for (int i = 0; i < deletionFlags.size(); i++) deletionFlags.set(i, false);
        send("+OK Deletion marks reset");
    }

    private void handleQuit() {
        for (int i = deletionFlags.size() - 1; i >= 0; i--) {
            if (deletionFlags.get(i)) {
                File f = emails.get(i);
                if (f.delete()) gui.log(clientId() + " Deleted: " + f.getName());
                else gui.log(clientId() + " Failed to delete: " + f.getName());
            }
        }
        send("+OK POP3 server signing off");
    }
}