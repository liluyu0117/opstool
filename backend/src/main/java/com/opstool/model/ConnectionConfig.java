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
    public String authType = "password"; // password | key (SSH)
    public String privateKey = ""; // SSH private key path
    public String keyPassEnc = ""; // encrypted private key passphrase
    public String sslMode = ""; // "", 关闭, 首选, 要求, 验证 CA, 双向验证
    public String sslCa = "";
    public String sslCert = "";
    public String sslKey = "";
    public String proxyUrl = ""; // http://host:port or socks5://host:port
    public String sentinelMaster = ""; // Redis Sentinel master name
    public String jumpChain = ""; // optional second-level SSH jump host id (multi-hop)
    public String groupId = ""; // connection group (folder) id, empty = ungrouped
    public long createdAt;
    public long updatedAt;
}
