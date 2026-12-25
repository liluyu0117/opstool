package com.opstool.util;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.stream.Stream;

/**
 * Resolves the OpsTool data directory. Data lives next to the installed application instead of ~/.opstool on C:.
 *
 * Resolution order:
 * 1. JVM system property {@code opstool.data.dir} (passed by the Electron shell as the install dir + /data)
 * 2. environment variable {@code OPSTOOL_DATA_DIR}
 * 3. derived from the jar/classes location:
 *    - packaged Electron ({@code .../resources/app.jar}) -> {@code <install dir>/data} (next to OpsTool.exe)
 *    - dev build ({@code .../target/ops-tool.jar}) -> {@code <module dir>/data} (i.e. backend/data)
 *    - otherwise -> {@code <jar dir>/data} or {@code <cwd>/data}
 *
 * On first run, if the new directory has no store files yet and the legacy {@code ~/.opstool} exists, its files are
 * copied over automatically so existing users keep their notes, SQL library and connections.
 */
public final class AppPaths {

    private static volatile Path dataDir;

    private AppPaths() {
    }

    public static Path dataDir() {
        Path d = dataDir;
        if (d == null) {
            synchronized (AppPaths.class) {
                d = dataDir;
                if (d == null) {
                    d = resolve();
                    dataDir = d;
                }
            }
        }
        return d;
    }

    private static Path resolve() {
        String configured = System.getProperty("opstool.data.dir");
        if (configured == null || configured.trim().isEmpty()) {
            configured = System.getenv("OPSTOOL_DATA_DIR");
        }
        Path dir;
        if (configured != null && !configured.trim().isEmpty()) {
            dir = Paths.get(configured.trim()).toAbsolutePath().normalize();
        } else {
            Path base = null;
            try {
                Path loc = Paths.get(AppPaths.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                        .toAbsolutePath().normalize();
                if (Files.isRegularFile(loc)) {
                    Path parent = loc.getParent();
                    String pn = parent == null ? "" : parent.getFileName().toString();
                    if ("resources".equalsIgnoreCase(pn) && parent.getParent() != null) {
                        // Electron packaged: <install dir>/resources/app.jar -> <install dir>/data
                        base = parent.getParent();
                    } else if ("target".equalsIgnoreCase(pn) && parent.getParent() != null) {
                        // dev jar: backend/target/ops-tool.jar -> backend/data
                        base = parent.getParent();
                    } else if (parent != null) {
                        base = parent;
                    }
                } else if (Files.isDirectory(loc)) {
                    Path parent = loc.getParent();
                    Path gp = parent == null ? null : parent.getParent();
                    String ln = loc.getFileName() == null ? "" : loc.getFileName().toString();
                    String pn = parent == null || parent.getFileName() == null ? "" : parent.getFileName().toString();
                    if ("target".equalsIgnoreCase(pn) && gp != null) {
                        base = gp;
                    } else if ("classes".equalsIgnoreCase(ln) && gp != null) {
                        base = gp;
                    } else {
                        base = parent;
                    }
                }
            } catch (Exception ignore) {
                // fall through
            }
            if (base == null) {
                base = Paths.get(System.getProperty("user.dir", ".")).toAbsolutePath().normalize();
            }
            dir = base.resolve("data").normalize();
        }
        try {
            Files.createDirectories(dir);
            migrateLegacy(dir);
        } catch (Exception ignore) {
            // directory creation / migration is best-effort; stores will surface real IO errors when persisting
        }
        return dir;
    }

    private static void migrateLegacy(Path newDir) {
        try {
            Path legacy = Paths.get(System.getProperty("user.home"), ".opstool").toAbsolutePath().normalize();
            if (!Files.isDirectory(legacy) || legacy.equals(newDir)) {
                return;
            }
            String[] markers = {"connections.json", "notes.json", "sql_library.json", "secret.key", "shares.json", "docker.json", "sync.json"};
            boolean newHasData = false;
            for (String m : markers) {
                if (Files.exists(newDir.resolve(m))) {
                    newHasData = true;
                    break;
                }
            }
            if (newHasData) {
                return;
            }
            boolean legacyHasData = false;
            for (String m : markers) {
                if (Files.exists(legacy.resolve(m))) {
                    legacyHasData = true;
                    break;
                }
            }
            if (!legacyHasData) {
                return;
            }
            final boolean[] copyFailed = {false};
            try (Stream<Path> walk = Files.walk(legacy)) {
                walk.forEach(src -> {
                    try {
                        Path dst = newDir.resolve(legacy.relativize(src).toString());
                        if (Files.isDirectory(src)) {
                            Files.createDirectories(dst);
                        } else {
                            Files.createDirectories(dst.getParent());
                            if (!Files.exists(dst)) {
                                Files.copy(src, dst, StandardCopyOption.COPY_ATTRIBUTES);
                            }
                        }
                    } catch (Exception ignore) {
                        copyFailed[0] = true;
                    }
                });
            }
            if (!copyFailed[0]) {
                // migration succeeded: remove the legacy C: copy so data no longer lives in the user home
                try (Stream<Path> walk = Files.walk(legacy)) {
                    walk.sorted(Comparator.reverseOrder()).forEach(src -> {
                        try {
                            Files.deleteIfExists(src);
                        } catch (Exception ignore) {
                            // best-effort cleanup
                        }
                    });
                }
            }
        } catch (Exception ignore) {
            // migration is best-effort
        }
    }
}
