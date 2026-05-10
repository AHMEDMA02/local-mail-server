# 1** import the mysql database

# 2** run runall.bat


# 3** for advenced use LoadBalancer with MassiveMailLoadTest :
$cp="lib\mysql-connector-j-8.0.33.jar;lib\json-20240303.jar;src\main\java"
java -cp "$cp" org.example.SmtpServerGUI 2501
java -cp "$cp" org.example.SmtpServerGUI 2502
java -cp "$cp" org.example.SmtpServerGUI 2503
java -cp "$cp" org.example.ImapServerGUI 1401
java -cp "$cp" org.example.ImapServerGUI 1402
java -cp "$cp" org.example.ImapServerGUI 1403
## run all :
cd C:\nginx-1.28.3
nginx.exe -s stop
nginx.exe
# then

java -cp "$cp" org.example.MassiveMailLoadTest