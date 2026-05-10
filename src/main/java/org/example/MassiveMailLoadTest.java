package org.example;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

public class MassiveMailLoadTest {

    private static final String SMTP_HOST = "127.0.0.1";
    private static final int SMTP_PORT = 25;

    private static final String IMAP_HOST = "127.0.0.1";
    private static final int IMAP_PORT = 143;

    private static final int TOTAL_USERS = 10000;
    private static final int THREAD_POOL_SIZE = 300;

    private static final String[][] USERS = {
            {"alice@example.com", "password123"},
            {"bob@example.com", "password456"}
    };

    private static final AtomicInteger smtpSuccess = new AtomicInteger();
    private static final AtomicInteger smtpFail = new AtomicInteger();
    private static final AtomicInteger imapSuccess = new AtomicInteger();
    private static final AtomicInteger imapFail = new AtomicInteger();

    public static void main(String[] args) throws InterruptedException {

        System.out.println("=== Massive Mail Load Test Started ===");
        System.out.println("Users to simulate: " + TOTAL_USERS);
        System.out.println("Thread pool size: " + THREAD_POOL_SIZE);

        ExecutorService executor = Executors.newFixedThreadPool(THREAD_POOL_SIZE);
        CountDownLatch latch = new CountDownLatch(TOTAL_USERS);

        long start = System.currentTimeMillis();

        for (int i = 0; i < TOTAL_USERS; i++) {
            final int userId = i;

            executor.submit(() -> {
                try {
                    Random random = new Random();
                    int action = random.nextInt(100);

                    if (action < 60) {
                        simulateSMTP(userId);
                    } else {
                        simulateIMAP(userId);
                    }
                } catch (Exception e) {
                    System.out.println("[ERROR] User " + userId + " -> " + e.getMessage());
                } finally {
                    latch.countDown();
                }
            });
        }

        latch.await();
        executor.shutdown();

        long end = System.currentTimeMillis();

        System.out.println("\n=== TEST FINISHED ===");
        System.out.println("Duration: " + (end - start) + " ms");

        System.out.println("\nSMTP Success: " + smtpSuccess.get());
        System.out.println("SMTP Fail: " + smtpFail.get());

        System.out.println("\nIMAP Success: " + imapSuccess.get());
        System.out.println("IMAP Fail: " + imapFail.get());
    }

    private static void simulateSMTP(int userId) {
        String[] sender = USERS[userId % USERS.length];
        String[] receiver = USERS[(userId + 1) % USERS.length];

        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(SMTP_HOST, SMTP_PORT), 5000);
            socket.setSoTimeout(5000);

            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream()));
            PrintWriter out = new PrintWriter(socket.getOutputStream(), true);

            readLineSafe(in);

            out.println("HELO localhost");
            readLineSafe(in);

            out.println("MAIL FROM:<" + sender[0] + ">");
            readLineSafe(in);

            out.println("RCPT TO:<" + receiver[0] + ">");
            readLineSafe(in);

            out.println("DATA");
            readLineSafe(in);

            out.println("Subject: Load Test Message " + userId);
            out.println("From: " + sender[0]);
            out.println("To: " + receiver[0]);
            out.println();
            out.println("This is an automated load test email from simulated user " + userId);
            out.println(".");

            readLineSafe(in);

            out.println("QUIT");
            readLineSafe(in);

            smtpSuccess.incrementAndGet();

        } catch (Exception e) {
            smtpFail.incrementAndGet();
        }
    }

    private static void simulateIMAP(int userId) {
        String[] user = USERS[userId % USERS.length];

        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(IMAP_HOST, IMAP_PORT), 5000);
            socket.setSoTimeout(5000);

            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream()));
            PrintWriter out = new PrintWriter(socket.getOutputStream(), true);

            readLineSafe(in);

            out.println("a001 LOGIN " + user[0] + " " + user[1]);
            readUntilTagged(in, "a001");

            out.println("a002 SELECT INBOX");
            readUntilTagged(in, "a002");

            out.println("a003 FETCH 1 BODY[HEADER.FIELDS (SUBJECT FROM)]");
            readUntilTagged(in, "a003");

            out.println("a004 LOGOUT");
            readUntilTagged(in, "a004");

            imapSuccess.incrementAndGet();

        } catch (Exception e) {
            imapFail.incrementAndGet();
        }
    }

    private static String readLineSafe(BufferedReader in) throws IOException {
        String line = in.readLine();
        if (line != null) {
            // Uncomment if you want verbose logging
            // System.out.println(line);
        }
        return line;
    }

    private static void readUntilTagged(BufferedReader in, String tag) throws IOException {
        String line;
        while ((line = in.readLine()) != null) {
            if (line.startsWith(tag)) {
                break;
            }
        }
    }
}
