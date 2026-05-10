# MailLab SMTP / POP3 / IMAP Project

This project contains:

- `SMTP` server
- `POP3` server
- `IMAP` server
- `RMI` authentication server
- `REST` web server
- simple Gmail-style webmail interface

## Prerequisites

Before running the project, make sure you have:

- Java 17 or newer
- Maven
- nginx
- xammp
- MySQL running locally
- the project database imported into MySQL

## Database

The application expects this database by default:

- database: `mailserver`
- host: `127.0.0.1`
- port: `3306`
- user: `root`

If needed, you can change runtime settings with environment variables such as:

- `MAIL_DB_URL`
- `MAIL_DB_USER`
- `MAIL_DB_PASS`
- `MAIL_SMTP_PORT`
- `MAIL_POP3_PORT`
- `MAIL_IMAP_PORT`
- `MAIL_API_PORT`
- `MAIL_AUTH_PORT`

## Quick Start

### 1. Compile everything

```bat
runall.bat -c
```

### 2. Start all services

```bat
runall.bat
```

This starts:

- SMTP server
- POP3 server
- IMAP server
- RMI authentication server
- web API and web interface

## Default Ports

The fixed default ports are:

- SMTP: `2525`
- POP3: `8110`
- IMAP: `8143`
- REST API / Web interface: `8080`
- Auth RMI: `1099`

## Web Interface

After starting the project, open:

```text
http://127.0.0.1:8080/
```

The interface includes only:

- login page
- inbox
- read message
- send new message

## Advanced Load Test

For advanced/manual testing, the project still includes:

- `org.example.SmtpServerGUI`
- `org.example.ImapServerGUI`
- `org.example.MassiveMailLoadTest`
- `org.example.TcpLoadBalancer`

Those are optional and are not required for normal execution with `runall.bat`.
