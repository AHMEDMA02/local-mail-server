package org.example;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

public class TcpLoadBalancer {

    private static final int SMTP_BALANCER_PORT = 2525;
    private static final int IMAP_BALANCER_PORT = 1143;

    private static final List<BackendServer> SMTP_BACKENDS = Arrays.asList(
            new BackendServer("127.0.0.1", 2501),
            new BackendServer("127.0.0.1", 2502),
            new BackendServer("127.0.0.1", 2503)
    );

    private static final List<BackendServer> IMAP_BACKENDS = Arrays.asList(
            new BackendServer("127.0.0.1", 1401),
            new BackendServer("127.0.0.1", 1402),
            new BackendServer("127.0.0.1", 1403)
    );

    private static final AtomicInteger smtpIndex = new AtomicInteger(0);
    private static final AtomicInteger imapIndex = new AtomicInteger(0);

    public static void main(String[] args) {

        ExecutorService executor = Executors.newCachedThreadPool();

        executor.submit(() ->
                startBalancer(SMTP_BALANCER_PORT, SMTP_BACKENDS, smtpIndex, "SMTP"));

        executor.submit(() ->
                startBalancer(IMAP_BALANCER_PORT, IMAP_BACKENDS, imapIndex, "IMAP"));

        System.out.println("================================");
        System.out.println("Load Balancer READY");
        System.out.println("SMTP  LB -> 127.0.0.1:" + SMTP_BALANCER_PORT);
        System.out.println("IMAP  LB -> 127.0.0.1:" + IMAP_BALANCER_PORT);
        System.out.println("NGINX  -> C:\\nginx-1.28.3 (web only)");
        System.out.println("================================");
    }

    private static void startBalancer(int listenPort,
                                       List<BackendServer> backends,
                                       AtomicInteger index,
                                       String protocol) {

        try (ServerSocket serverSocket = new ServerSocket(listenPort)) {

            System.out.println(protocol + " LB listening on " + listenPort);

            while (true) {
                Socket clientSocket = serverSocket.accept();

                BackendServer backend = getNextBackend(backends, index);

                System.out.println("[" + protocol + "] -> "
                        + backend.host + ":" + backend.port);

                new Thread(() ->
                        handleClient(clientSocket, backend)
                ).start();
            }

        } catch (IOException e) {
            System.out.println("[ERROR] " + protocol + " LB: " + e.getMessage());
        }
    }

    private static BackendServer getNextBackend(List<BackendServer> backends,
                                                 AtomicInteger index) {
        int i = Math.abs(index.getAndIncrement() % backends.size());
        return backends.get(i);
    }

    private static void handleClient(Socket clientSocket, BackendServer backend) {

        try (
                Socket backendSocket = new Socket(backend.host, backend.port);
                InputStream clientIn = clientSocket.getInputStream();
                OutputStream clientOut = clientSocket.getOutputStream();
                InputStream backendIn = backendSocket.getInputStream();
                OutputStream backendOut = backendSocket.getOutputStream()
        ) {

            Thread t1 = new Thread(() -> pipe(clientIn, backendOut));
            Thread t2 = new Thread(() -> pipe(backendIn, clientOut));

            t1.start();
            t2.start();

            t1.join();
            t2.join();

        } catch (Exception e) {
            System.out.println("Connection error: " + e.getMessage());
        } finally {
            try {
                clientSocket.close();
            } catch (IOException ignored) {}
        }
    }

    private static void pipe(InputStream in, OutputStream out) {
        byte[] buffer = new byte[8192];
        int len;

        try {
            while ((len = in.read(buffer)) != -1) {
                out.write(buffer, 0, len);
                out.flush();
            }
        } catch (IOException ignored) {}
    }

    static class BackendServer {
        String host;
        int port;

        BackendServer(String h, int p) {
            host = h;
            port = p;
        }
    }
}