package com.opstool.model;

public class DockerConnectionConfig {
    public String id;
    public String name;
    public String mode = "tcp"; // socket | tcp | ssh
    public String host = "127.0.0.1";
    public int port = 2375;
    public String socketPath = "/var/run/docker.sock";
    public String sshTunnelId = "";
    public long createdAt;
}
