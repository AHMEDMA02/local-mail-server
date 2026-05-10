# run all :
cd C:\nginx-1.28.3
nginx.exe -s stop
nginx.exe



cd "C:\Users\ahmed\Desktop\Partie01-02_Implementation_SMTP_POP3\Partie01-02\src\main\java"
java -cp ".;..\..\..\lib\mysql-connector-j-8.0.33.jar" org.example.RestApiServer
$LIB = "..\..\..\lib\*"
javac -cp ".;$LIB" org\example\ImapServerGUI.java
java -cp ".;$LIB" org.example.SmtpServerGUI 
.\run.bat auth



# for advenced use LoadBalancer with MassiveMailLoadTest :
cd "C:\Users\ahmed\Desktop\TPs\Systèmes Distribués\TP\Partie01-02_Implementation_SMTP_POP3\Partie01-02"
$cp="lib\mysql-connector-j-8.0.33.jar;lib\json-20240303.jar;src\main\java"
java -cp "$cp" org.example.SmtpServerGUI 2501
java -cp "$cp" org.example.SmtpServerGUI 2502
java -cp "$cp" org.example.SmtpServerGUI 2503
java -cp "$cp" org.example.ImapServerGUI 1401
java -cp "$cp" org.example.ImapServerGUI 1402
java -cp "$cp" org.example.ImapServerGUI 1403

# then

java -cp "$cp" org.example.MassiveMailLoadTest