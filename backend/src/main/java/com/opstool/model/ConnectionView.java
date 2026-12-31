package com.opstool.model;

/**
 * Safe view of a connection returned to the browser (no password).
 */
public class ConnectionView {
    public String id;
    public String name;
    public String type;
    public String host;
    public int port;
    public String username;
    public boolean hasPassword;
    public String database;
    public String sshTunnelId;
    public String sshTunnelName;
    public String groupId;
    public String authType;
    public String privateKey;
    public boolean hasKeyPass;
    public String sslMode;
    public String sslCa;
    public String sslCert;
    public String sslKey;
    public String proxyUrl;
    public String sentinelMaster;
    public String jumpChain;
    public long createdAt;

    public static ConnectionView from(ConnectionConfig c, String tunnelName) {
        ConnectionView v = new ConnectionView();
        v.id = c.id;
        v.name = c.name;
        v.type = c.type;
        v.host = c.host;
        v.port = c.port;
        v.username = c.username;
        v.hasPassword = c.passwordEnc != null && !c.passwordEnc.isEmpty();
        v.database = c.database;
        v.sshTunnelId = c.sshTunnelId;
        v.sshTunnelName = tunnelName;
        v.groupId = c.groupId == null ? "" : c.groupId;
        v.authType = c.authType == null || c.authType.isEmpty() ? "password" : c.authType;
        v.privateKey = c.privateKey == null ? "" : c.privateKey;
        v.hasKeyPass = c.keyPassEnc != null && !c.keyPassEnc.isEmpty();
        v.sslMode = c.sslMode == null ? "" : c.sslMode;
        v.sslCa = c.sslCa == null ? "" : c.sslCa;
        v.sslCert = c.sslCert == null ? "" : c.sslCert;
        v.sslKey = c.sslKey == null ? "" : c.sslKey;
        v.proxyUrl = c.proxyUrl == null ? "" : c.proxyUrl;
        v.sentinelMaster = c.sentinelMaster == null ? "" : c.sentinelMaster;
        v.jumpChain = c.jumpChain == null ? "" : c.jumpChain;
        v.createdAt = c.createdAt;
        return v;
    }
}
