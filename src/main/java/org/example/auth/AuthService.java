package org.example.auth;

import java.rmi.Remote;
import java.rmi.RemoteException;
import java.util.List;

public interface AuthService extends Remote {

    // login -> returns token
    String login(String username, String password)
            throws RemoteException;

    // validate token
    boolean validateToken(String token)
            throws RemoteException;

    String getUserFromToken(String token)
            throws RemoteException;

    void logout(String token)
            throws RemoteException;

    boolean createUser(String username, String password)
            throws RemoteException;

    boolean updateUser(String username, String password)
            throws RemoteException;

    boolean deleteUser(String username)
            throws RemoteException;

    List<String> listUsers()
            throws RemoteException;
}