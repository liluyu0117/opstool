package com.opstool.model;

/**
 * Persisted connection profile. The password is stored encrypted in {@link #passwordEnc}.
 */
public class ConnectionConfig {
    public String id;
    public String name;
    public String type; // SSH | MYSQL | REDIS
    public String host;
    public int port;
    public String username;
    public String passwordEnc;
    public String database = ""; // MySQL default schema / Redis db index
    public String sshTunnelId = ""; // optional jump host (SSH connection id)
    public String groupId = ""; // connection group (folder) id, empty = ungrouped
    public long createdAt;
    public long updatedAt;
}
