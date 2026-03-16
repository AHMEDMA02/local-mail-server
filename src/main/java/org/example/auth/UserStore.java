package org.example.auth;

import java.io.*;
import java.util.*;
import org.json.JSONObject;

public class UserStore {

    private final File file = new File("users.json");
    private final Map<String,String> users = new HashMap<>();

    public UserStore() {
        load();
    }

    private synchronized void load() {

        try {

            if(!file.exists()){
                save();
                return;
            }

            String content =
                    new String(java.nio.file.Files.readAllBytes(file.toPath()));

            if(content.isEmpty()) return;

            JSONObject json = new JSONObject(content);
            JSONObject u = json.getJSONObject("users");

            for(String key : u.keySet())
                users.put(key, u.getString(key));

        } catch(Exception e){
            e.printStackTrace();
        }
    }

    private synchronized void save() {

        try {

            JSONObject root = new JSONObject();
            JSONObject u = new JSONObject(users);

            root.put("users", u);

            try(PrintWriter pw = new PrintWriter(file)){
                pw.write(root.toString(4));
            }

        } catch(Exception e){
            e.printStackTrace();
        }
    }

    public synchronized boolean check(String u,String p){
        return users.containsKey(u)
                && users.get(u).equals(p);
    }

    public synchronized boolean create(String u,String p){
        if(users.containsKey(u)) return false;
        users.put(u,p);
        save();
        return true;
    }

    public synchronized boolean update(String u,String p){
        if(!users.containsKey(u)) return false;
        users.put(u,p);
        save();
        return true;
    }

    public synchronized boolean delete(String u){
        if(users.remove(u)==null) return false;
        save();
        return true;
    }

    public synchronized List<String> list(){
        return new ArrayList<>(users.keySet());
    }
}