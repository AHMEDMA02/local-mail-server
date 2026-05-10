package org.example;

import java.util.LinkedHashMap;
import java.util.Map;

public final class ServerConfig {

    private static final String DEFAULT_HOST = "127.0.0.1";
    private static final int DEFAULT_SMTP_PORT = 2525;
    private static final int DEFAULT_POP3_PORT = 8110;
    private static final int DEFAULT_IMAP_PORT = 8143;
    private static final int DEFAULT_API_PORT = 8080;
    private static final int DEFAULT_AUTH_PORT = 1099;
    private static final String DEFAULT_DB_URL = "jdbc:mysql://127.0.0.1:3306/mailserver";
    private static final String DEFAULT_DB_USER = "root";
    private static final String DEFAULT_DB_PASS = "";

    private ServerConfig() {}

    public static String host() {
        return setting("mail.host", "MAIL_HOST", DEFAULT_HOST);
    }

    public static int smtpPort() {
        return intSetting("mail.smtp.port", "MAIL_SMTP_PORT", DEFAULT_SMTP_PORT);
    }

    public static int pop3Port() {
        return intSetting("mail.pop3.port", "MAIL_POP3_PORT", DEFAULT_POP3_PORT);
    }

    public static int imapPort() {
        return intSetting("mail.imap.port", "MAIL_IMAP_PORT", DEFAULT_IMAP_PORT);
    }

    public static int apiPort() {
        return intSetting("mail.api.port", "MAIL_API_PORT", DEFAULT_API_PORT);
    }

    public static int authPort() {
        return intSetting("mail.auth.port", "MAIL_AUTH_PORT", DEFAULT_AUTH_PORT);
    }

    public static String dbUrl() {
        return setting("mail.db.url", "MAIL_DB_URL", DEFAULT_DB_URL);
    }

    public static String dbUser() {
        return setting("mail.db.user", "MAIL_DB_USER", DEFAULT_DB_USER);
    }

    public static String dbPassword() {
        return setting("mail.db.pass", "MAIL_DB_PASS", DEFAULT_DB_PASS);
    }

    public static int resolvePort(String[] args, int fallback) {
        if (args == null || args.length == 0 || args[0] == null || args[0].isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(args[0].trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    public static String apiBaseUrl() {
        return "http://" + host() + ":" + apiPort();
    }

    public static Map<String, Object> runtimeMap() {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("host", host());
        config.put("smtpPort", smtpPort());
        config.put("pop3Port", pop3Port());
        config.put("imapPort", imapPort());
        config.put("apiPort", apiPort());
        config.put("authPort", authPort());
        config.put("dbUrl", dbUrl());
        config.put("dbUser", dbUser());
        return config;
    }

    private static String setting(String propertyName, String envName, String fallback) {
        String property = System.getProperty(propertyName);
        if (property != null && !property.isBlank()) {
            return property.trim();
        }
        String env = System.getenv(envName);
        if (env != null && !env.isBlank()) {
            return env.trim();
        }
        return fallback;
    }

    private static int intSetting(String propertyName, String envName, int fallback) {
        String raw = setting(propertyName, envName, String.valueOf(fallback));
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }
}
