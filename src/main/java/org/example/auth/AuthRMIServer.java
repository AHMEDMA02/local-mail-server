package org.example.auth;

import org.example.ServerConfig;

import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.ExportException;

public class AuthRMIServer {
    public static void main(String[] args) {
        int port = ServerConfig.resolvePort(args, ServerConfig.authPort());
        try {
            Registry registry;
            try {
                registry = LocateRegistry.createRegistry(port);
            } catch (ExportException alreadyRunning) {
                registry = LocateRegistry.getRegistry(ServerConfig.host(), port);
            }
            AuthService service = new AuthServiceImpl();
            registry.rebind("AuthService", service);
            System.out.println("RMI Authentication Server READY on port " + port);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}
