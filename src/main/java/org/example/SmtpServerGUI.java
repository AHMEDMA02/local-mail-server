package org.example;

import javax.swing.*;
import java.awt.*;
import java.io.*;
import java.net.*;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.List;
import org.json.JSONObject;

public class SmtpServerGUI {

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
        SwingUtilities.invokeLater(() -> new SmtpServerGUI().createGUI());
    }

    private void createGUI() {
        frame = new JFrame("SMTP Server Administration");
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
            eventLogFile = new PrintWriter(new FileWriter("logs/server_events.log", true), true);
        } catch (IOException e) { log("Cannot create log file: " + e.getMessage()); }

        new Thread(() -> {
            try {
                serverSocket = new ServerSocket(25);
                log("SMTP Server started on port 25");
                while (running) {
                    try {
                        Socket client = serverSocket.accept();
                        addClient(client);
                        log(client.getRemoteSocketAddress() + " connected");
                        new SmtpSessionGUI(client, this).start();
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

// ====================== SMTP SESSION GUI ======================
class SmtpSessionGUI extends Thread {

    private final Socket socket;
    private final SmtpServerGUI gui;
    private BufferedReader in;
    private PrintWriter out;

    private static final File USERS_FILE = new File("users.json");

    private enum State {
        CONNECTED, HELO_DONE, MAIL_DONE, RCPT_DONE, DATA_MODE
    }

    private State state = State.CONNECTED;
    private String sender;
    private final List<String> recipients = new ArrayList<>();
    private final StringBuilder dataBuffer = new StringBuilder();

    public SmtpSessionGUI(Socket socket, SmtpServerGUI gui) {
        this.socket = socket;
        this.gui    = gui;
    }

    private String clientId() { return socket.getRemoteSocketAddress().toString(); }

    // ========== USER EXISTS CHECK ==========
    private boolean userExists(String username) {
        try {
            if (!USERS_FILE.exists()) return false;
            String content = new String(Files.readAllBytes(USERS_FILE.toPath()));
            JSONObject json  = new JSONObject(content);
            JSONObject users = json.getJSONObject("users");
            return users.has(username);
        } catch (Exception e) {
            gui.log("User check error: " + e.getMessage());
            return false;
        }
    }

    @Override
    public void run() {
        try {
            in  = new BufferedReader(new InputStreamReader(socket.getInputStream()));
            out = new PrintWriter(socket.getOutputStream(), true);
            send("220 smtp.example.com Service Ready");

            String line;
            while (gui.isRunning() && (line = in.readLine()) != null) {
                gui.log(clientId() + " | C: " + line);

                if (state == State.DATA_MODE) {
                    if (line.equals(".")) {
                        storeEmail(dataBuffer.toString());
                        dataBuffer.setLength(0);
                        state = State.HELO_DONE;
                        send("250 OK: Message accepted");
                    } else {
                        dataBuffer.append(line).append("\r\n");
                    }
                    continue;
                }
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
        String command = extractToken(line).toUpperCase();
        String arg     = extractArgument(line);
        switch (command) {
            case "HELO":
            case "EHLO": handleHelo(arg);     break;
            case "MAIL": handleMail(arg);     break;
            case "RCPT": handleRcpt(arg);     break;
            case "DATA": handleData();        break;
            case "QUIT":
                send("221 smtp.example.com Service closing transmission channel");
                break;
            default: send("500 Command unrecognized");
        }
    }

    private void handleHelo(String arg) {
        state = State.HELO_DONE;
        sender = null;
        recipients.clear();
        send("250 Hello " + arg);
    }

    private void handleMail(String arg) {
        if (state != State.HELO_DONE) { send("503 Bad sequence of commands"); return; }
        if (!arg.toUpperCase().matches("^FROM:\\s*<[^>]+>$")) {
            send("501 Syntax error in parameters or arguments");
            return;
        }

        String potentialEmail = arg.substring(5).trim();
        potentialEmail = potentialEmail.substring(1, potentialEmail.length() - 1).trim();
        String email = extractEmail(potentialEmail);

        if (email == null) { send("501 Syntax error"); return; }

        String username = email.split("@")[0];

        // ---- CHECK users.json DIRECTLY (no RMI) ----
        if (!userExists(username)) {
            send("535 Authentication failed: sender not found");
            return;
        }
        // --------------------------------------------

        sender = email;
        state  = State.MAIL_DONE;
        send("250 OK");
    }

    private void handleRcpt(String arg) {
        if (state != State.MAIL_DONE && state != State.RCPT_DONE) {
            send("503 Bad sequence of commands"); return;
        }
        if (!arg.toUpperCase().startsWith("TO:")) { send("501 Syntax error"); return; }

        String email = extractEmail(arg.substring(3).trim());
        if (email == null) { send("501 Syntax error"); return; }

        String username = email.split("@")[0];
        File userDir = new File("mailserver/" + username);
        if (!userDir.exists()) userDir.mkdirs();

        recipients.add(email);
        state = State.RCPT_DONE;
        send("250 OK");
    }

    private void handleData() {
        if (state != State.RCPT_DONE || recipients.isEmpty()) {
            send("503 Bad sequence of commands"); return;
        }
        state = State.DATA_MODE;
        send("354 Start mail input; end with <CRLF>.<CRLF>");
    }

    private String extractToken(String line) {
        String[] parts = line.split(" ");
        return parts.length > 0 ? parts[0] : "";
    }

    private String extractArgument(String line) {
        int i = line.indexOf(' ');
        return i > 0 ? line.substring(i + 1).trim() : "";
    }

    private String extractEmail(String input) {
        input = input.replaceAll("[<>]", "").trim();
        if (input.contains("@")
                && input.indexOf("@") > 0
                && input.indexOf("@") < input.length() - 1) {
            return input;
        }
        return null;
    }

    private void send(String msg) {
        out.println(msg);
        gui.log(clientId() + " | S: " + msg);
    }

    private void storeEmail(String content) {
        String timestamp = new SimpleDateFormat("yyyyMMdd_HHmmss").format(new Date());
        for (String recipient : recipients) {
            String username = recipient.split("@")[0];
            File dir = new File("mailserver/" + username);
            if (!dir.exists()) dir.mkdirs();
            File file = new File(dir, timestamp + ".txt");
            try (PrintWriter writer = new PrintWriter(new FileWriter(file))) {
                writer.println("From: " + sender);
                writer.println("To: " + recipient);
                writer.println("Date: " + new Date());
                writer.println();
                writer.println(content);
                gui.log(clientId() + " Stored email for " + recipient);
            } catch (IOException e) {
                gui.log("Error storing email: " + e.getMessage());
            }
        }
    }
}
