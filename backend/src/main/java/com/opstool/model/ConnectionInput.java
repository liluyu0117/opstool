package com.opstool.model;

/**
 * Payload for creating / updating a connection. Password is plaintext on input and never returned.
 */
public class ConnectionInput {
    public String name;
    public String type;
    public String host;
    public Integer port;
    public String username;
    public String password;
    public String database;
    public String sshTunnelId;
    public String groupId;
}
