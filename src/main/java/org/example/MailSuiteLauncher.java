package org.example;

import java.awt.Desktop;
import java.net.URI;
import java.util.concurrent.CountDownLatch;

public class MailSuiteLauncher {

    public static void main(String[] args) throws InterruptedException {
        System.out.println("[SUITE] Starting mail lab stack");
        System.out.println("[SUITE] API   : " + ServerConfig.apiBaseUrl());
        System.out.println("[SUITE] SMTP  : " + ServerConfig.smtpPort());
        System.out.println("[SUITE] POP3  : " + ServerConfig.pop3Port());
        System.out.println("[SUITE] IMAP  : " + ServerConfig.imapPort());
        System.out.println("[SUITE] AUTH  : " + ServerConfig.authPort());
        System.out.println("[SUITE] DB    : " + ServerConfig.dbUrl());

        startService("Auth RMI", () -> org.example.auth.AuthRMIServer.main(new String[]{
            String.valueOf(ServerConfig.authPort())
        }));
        Thread.sleep(700);

        startService("SMTP", () -> SmtpServer.main(new String[]{
            String.valueOf(ServerConfig.smtpPort())
        }));
        startService("POP3", () -> Pop3Server.main(new String[]{
            String.valueOf(ServerConfig.pop3Port())
        }));
        startService("IMAP", () -> ImapServer.main(new String[]{
            String.valueOf(ServerConfig.imapPort())
        }));
        startService("REST API", () -> RestApiServer.main(new String[]{
            String.valueOf(ServerConfig.apiPort())
        }));

        Thread.sleep(1800);
        openBrowser();
        System.out.println("[SUITE] All services launched. Press Ctrl+C to stop everything.");

        new CountDownLatch(1).await();
    }

    private static void startService(String name, ServiceRunnable runnable) {
        Thread thread = new Thread(() -> {
            try {
                runnable.run();
            } catch (Throwable error) {
                System.err.println("[SUITE] " + name + " stopped: " + error.getMessage());
                error.printStackTrace(System.err);
            }
        }, "mail-suite-" + name.toLowerCase().replace(" ", "-"));
        thread.setDaemon(false);
        thread.start();
    }

    private static void openBrowser() {
        try {
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().browse(new URI(ServerConfig.apiBaseUrl()));
            }
        } catch (Exception ignored) {
            System.out.println("[SUITE] Open the web UI manually at " + ServerConfig.apiBaseUrl());
        }
    }

    @FunctionalInterface
    private interface ServiceRunnable {
        void run() throws Exception;
    }
}
