package edu.guc.messaging.config;

/**
 * Server settings. Defaults are fine for development.
 * Port can be overridden with the first CLI argument or the PORT environment variable.
 */
public record ServerConfig(String host, int port, String dbPath) {
    public static ServerConfig fromArgs(String[] args) {
        int port = 8080;
        String env = System.getenv("PORT");
        if (env != null && !env.isBlank()) port = Integer.parseInt(env.trim());
        if (args.length > 0) port = Integer.parseInt(args[0].trim());
        // 0.0.0.0 = listen on ALL network interfaces, so phones on the same Wi-Fi can reach us.
        return new ServerConfig("0.0.0.0", port, "messaging.db");
    }
}
