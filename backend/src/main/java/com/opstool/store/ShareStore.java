package com.opstool.store;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/**
 * Local share registry (~/.opstool/shares.json): records what this app has shared and imported.
 */
@Component
public class ShareStore {

    private final ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private final Path dir = Paths.get(System.getProperty("user.home"), ".opstool");
    private final Path file = dir.resolve("shares.json");
    public final Data data = new Data();

    public static class Data {
        public List<ShareRecord> shares = new ArrayList<>();
        public List<ImportedRecord> imported = new ArrayList<>();
    }

    public static class ShareRecord {
        public String id;
        public String code;
        public String connId;
        public String name;
        public String type;
        public String host;
        public int port;
        public String username;
        public String passwordEnc;
        public String database;
        public String sshTunnelId;
        public String perm; // use | readonly | edit
        public boolean includePassword;
        public long expiresAt; // 0 = never
        public boolean revoked;
        public int usedCount;
        public String note;
        public long createdAt;
    }

    public static class ImportedRecord {
        public String id;
        public String code;
        public String name;
        public String type;
        public String host;
        public int port;
        public String username;
        public String perm;
        public String note;
        public String connectionId;
        public long importedAt;
    }

    @PostConstruct
    public synchronized void load() {
        try {
            if (Files.exists(file)) {
                Data loaded = mapper.readValue(Files.readString(file, StandardCharsets.UTF_8), Data.class);
                data.shares.clear();
                data.imported.clear();
                data.shares.addAll(loaded.shares);
                data.imported.addAll(loaded.imported);
            }
        } catch (Exception e) {
            throw new IllegalStateException("Failed to read shares: " + e.getMessage(), e);
        }
    }

    public synchronized void persist() {
        try {
            Files.createDirectories(dir);
            Path tmp = dir.resolve("shares.json.tmp");
            Files.writeString(tmp, mapper.writeValueAsString(data), StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to save shares: " + e.getMessage(), e);
        }
    }
}
