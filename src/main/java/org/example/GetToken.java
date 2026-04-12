package org.example;

import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import org.example.auth.AuthService;

public class GetToken {
    public static void main(String[] args) throws Exception {
        Registry registry = LocateRegistry.getRegistry("localhost", 1099);
        AuthService auth = (AuthService) registry.lookup("AuthService");

        // First create the user (if not exists)
        boolean created = auth.createUser("receiver", "password123");
        System.out.println("User created: " + created);

        // Login and get token
        String token = auth.login("receiver", "password123");
        System.out.println("Token: " + token);
    }
}
