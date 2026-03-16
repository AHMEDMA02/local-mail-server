package org.example;

import java.io.*;
import java.net.*;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.*;
import org.json.JSONObject;

public class SmtpServer {

    private static final int PORT = 25;

    public static void main(String[] args) {
        try (ServerSocket serverSocket = new ServerSocket(PORT)) {
            System.out.println("SMTP Server started on port " + PORT);
            while (true) {
                Socket clientSocket = serverSocket.accept();
                System.out.println("Connection from " + clientSocket.getInetAddress());
                new SmtpSession(clientSocket).start();
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
    }
}

// ======================================================
// SMTP SESSION
// ======================================================
class SmtpSession extends Thread {

    private Socket socket;
    private BufferedReader in;
    private PrintWriter out;

    private static final File USERS_FILE = new File("users.json");

    private enum SmtpState {
        CONNECTED, HELO_RECEIVED, MAIL_FROM_SET, RCPT_TO_SET, DATA_RECEIVING
    }

    private SmtpState state = SmtpState.CONNECTED;
    private String sender;
    private List<String> recipients = new ArrayList<>();
    private StringBuilder dataBuffer = new StringBuilder();

    public SmtpSession(Socket socket) {
        this.socket = socket;
    }

    // ========== USER EXISTS CHECK (reads users.json directly) ==========
    private boolean userExists(String username) {
        try {
            if (!USERS_FILE.exists()) return false;
            String content = new String(Files.readAllBytes(USERS_FILE.toPath()));
            JSONObject json  = new JSONObject(content);
            JSONObject users = json.getJSONObject("users");
            return users.has(username);
        } catch (Exception e) {
            System.err.println("User check error: " + e.getMessage());
            return false;
        }
    }

    @Override
    public void run() {
        try {
            in  = new BufferedReader(new InputStreamReader(socket.getInputStream()));
            out = new PrintWriter(socket.getOutputStream(), true);
            out.println("220 smtp.example.com Service Ready");

            String line;
            while ((line = in.readLine()) != null) {
                System.out.println("C: " + line);

                if (state == SmtpState.DATA_RECEIVING) {
                    if (line.equals(".")) {
                        storeEmail(dataBuffer.toString());
                        dataBuffer.setLength(0);
                        state = SmtpState.HELO_RECEIVED;
                        out.println("250 OK: Message accepted for delivery");
                    } else {
                        dataBuffer.append(line).append("\r\n");
                    }
                    continue;
                }

                String command  = extractToken(line).toUpperCase();
                String argument = extractArgument(line);

                switch (command) {
                    case "HELO":
                    case "EHLO":  handleHelo(argument);     break;
                    case "MAIL":  handleMailFrom(argument);  break;
                    case "RCPT":  handleRcptTo(argument);    break;
                    case "DATA":  handleData();              break;
                    case "QUIT":  handleQuit(); return;
                    default: out.println("500 Command unrecognized");
                }
            }
        } catch (IOException e) {
            e.printStackTrace();
        } finally {
            try { socket.close(); } catch (IOException ignored) {}
        }
    }

    private void handleHelo(String arg) {
        state = SmtpState.HELO_RECEIVED;
        sender = "";
        recipients.clear();
        out.println("250 Hello " + arg);
    }

    private void handleMailFrom(String arg) {
        if (!arg.toUpperCase().matches("^FROM:\\s*<[^>]+>$")) {
            out.println("501 Syntax error in parameters or arguments");
            return;
        }

        String potentialEmail = arg.substring(5).trim();
        potentialEmail = potentialEmail.substring(1, potentialEmail.length() - 1).trim();
        String email = extractEmail(potentialEmail);

        if (email == null) {
            out.println("501 Syntax error in parameters or arguments");
            return;
        }

        String username = email.split("@")[0];

        // ---- CHECK users.json DIRECTLY (no RMI) ----
        if (!userExists(username)) {
            out.println("535 Authentication failed: sender not found");
            return;
        }
        // --------------------------------------------

        sender = email;
        state  = SmtpState.MAIL_FROM_SET;
        out.println("250 OK");
    }

    private void handleRcptTo(String arg) {
        if (state != SmtpState.MAIL_FROM_SET && state != SmtpState.RCPT_TO_SET) {
            out.println("503 Bad sequence of commands");
            return;
        }
        if (!arg.toUpperCase().startsWith("TO:")) {
            out.println("501 Syntax error in parameters or arguments");
            return;
        }

        String email = extractEmail(arg.substring(3).trim());
        if (email == null) {
            out.println("501 Syntax error in parameters or arguments");
            return;
        }

        String username = email.split("@")[0];
        File userDir = new File("mailserver/" + username);
        if (!userDir.exists()) userDir.mkdirs();

        recipients.add(email);
        state = SmtpState.RCPT_TO_SET;
        out.println("250 OK");
    }

    private void handleData() {
        if (state != SmtpState.RCPT_TO_SET || recipients.isEmpty()) {
            out.println("503 Bad sequence of commands");
            return;
        }
        state = SmtpState.DATA_RECEIVING;
        out.println("354 Start mail input; end with <CRLF>.<CRLF>");
    }

    private void handleQuit() {
        out.println("221 smtp.example.com Service closing transmission channel");
    }

    private String extractToken(String line) {
        String[] parts = line.split(" ");
        return parts.length > 0 ? parts[0] : "";
    }

    private String extractArgument(String line) {
        int index = line.indexOf(' ');
        return index > 0 ? line.substring(index).trim() : "";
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

    private void storeEmail(String data) {
        String timestamp = new SimpleDateFormat("yyyyMMdd_HHmmss").format(new Date());
        for (String recipient : recipients) {
            String username = recipient.split("@")[0];
            File userDir    = new File("mailserver/" + username);
            if (!userDir.exists()) userDir.mkdirs();

            File emailFile = new File(userDir, timestamp + ".txt");
            try (PrintWriter writer = new PrintWriter(new FileWriter(emailFile))) {
                writer.println("From: " + sender);
                writer.println("To: " + String.join(", ", recipients));
                writer.println("Date: " + new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss Z").format(new Date()));
                writer.println("Subject: Test Email");
                writer.println();
                writer.print(data);
                System.out.println("Stored email for " + recipient);
            } catch (IOException e) {
                System.err.println("Error storing email: " + e.getMessage());
            }
        }
    }
}