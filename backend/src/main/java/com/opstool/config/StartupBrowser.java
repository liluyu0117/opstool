package com.opstool.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.awt.Desktop;
import java.net.URI;

/**
 * Opens the default browser at the local UI once the server is ready.
 * Only enabled when started with -Dopstool.open-browser=true (set by the packaged launcher).
 */
@Component
public class StartupBrowser {

    private final Environment env;
    private final int port;

    public StartupBrowser(Environment env, @Value("${server.port:18080}") int port) {
        this.env = env;
        this.port = port;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        if (!"true".equalsIgnoreCase(env.getProperty("opstool.open-browser", "false"))) {
            return;
        }
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI.create("http://127.0.0.1:" + port + "/"));
            }
        } catch (Exception ignored) {
            // opening the browser is best-effort
        }
    }
}
