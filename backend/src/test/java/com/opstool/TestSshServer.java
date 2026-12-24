package com.opstool;

import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider;
import org.apache.sshd.server.shell.ProcessShellFactory;
import org.apache.sshd.sftp.server.SftpSubsystemFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;

/**
 * Tiny local SSH/SFTP server for prototype end-to-end testing.
 * Usage: TestSshServer [port] [sftpRoot]
 * Credentials: tester / secret
 */
public class TestSshServer {

    public static void main(String[] args) throws Exception {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 2222;
        Path root = Paths.get(args.length > 1 ? args[1]
                : "C:/Users/22920/AppData/Local/Temp/opstool-it/sftp-root");
        Files.createDirectories(root);
        Path hostKey = Paths.get(System.getProperty("java.io.tmpdir"), "opstool-hostkey.ser");

        SshServer sshd = SshServer.setUpDefaultServer();
        sshd.setHost("127.0.0.1");
        sshd.setPort(port);
        sshd.setKeyPairProvider(new SimpleGeneratorHostKeyProvider(hostKey));
        sshd.setPasswordAuthenticator((username, password, session) ->
                "tester".equals(username) && "secret".equals(password));
        sshd.setFileSystemFactory(new VirtualFileSystemFactory(root));
        sshd.setSubsystemFactories(Collections.singletonList(new SftpSubsystemFactory()));
        sshd.setShellFactory(new ProcessShellFactory("cmd.exe"));
        sshd.start();
        System.out.println("TEST_SSH_SERVER_READY port=" + port + " root=" + root);
        Thread.sleep(Long.MAX_VALUE);
    }
}
