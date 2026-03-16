package org.example.auth;

import java.rmi.server.UnicastRemoteObject;
import java.rmi.RemoteException;
import java.util.List;

public class AuthServiceImpl
        extends UnicastRemoteObject
        implements AuthService {

    private final UserStore store;
    private final TokenManager tokens;

    protected AuthServiceImpl() throws RemoteException {
        store = new UserStore();
        tokens = new TokenManager();
    }

    @Override
    public String login(String u,String p)
            throws RemoteException {

        if(store.check(u,p)) {
            return tokens.createToken(u);
        }
        return null;
    }

    @Override
    public boolean validateToken(String token)
            throws RemoteException {
        return tokens.validate(token);
    }

    @Override
    public String getUserFromToken(String token)
            throws RemoteException {
        return tokens.getUser(token);
    }

    @Override
    public void logout(String token)
            throws RemoteException {
        tokens.remove(token);
    }

    @Override
    public boolean createUser(String u,String p)
            throws RemoteException {
        return store.create(u,p);
    }

    @Override
    public boolean updateUser(String u,String p)
            throws RemoteException {
        return store.update(u,p);
    }

    @Override
    public boolean deleteUser(String u)
            throws RemoteException {
        return store.delete(u);
    }

    @Override
    public List<String> listUsers()
            throws RemoteException {
        return store.list();
    }
}