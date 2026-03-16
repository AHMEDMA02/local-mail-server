package org.example.auth;

import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;

public class AuthRMIServer {

    public static void main(String[] args) {

        try {

            Registry registry = LocateRegistry.createRegistry(1099);

            AuthService service = new AuthServiceImpl();

            registry.rebind("AuthService", service);

            System.out.println("RMI Authentication Server READY");

        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}