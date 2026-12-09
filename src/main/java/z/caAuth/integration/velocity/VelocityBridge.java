package z.caAuth.integration.velocity;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import org.bukkit.plugin.java.JavaPlugin;
import z.caAuth.account.AccountManager;
import z.caAuth.account.BindingType;
import z.caAuth.binding.TwinkService;
import z.caAuth.config.AuthConfig;
import z.caAuth.config.MainConfig;
import z.caAuth.login.LoginConfirmationManager;
import z.caAuth.login.LoginConfirmationManager.ExternalResult;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class VelocityBridge {

    private static final int MAX_BODY_BYTES = 4096;
    private static final String SECRET_HEADER = "X-Auth-Secret";

    private final JavaPlugin plugin;
    private final MainConfig mainConfig;
    private final AuthConfig authConfig;
    private final AccountManager accountManager;
    private final LoginConfirmationManager confirmationManager;
    private final TwinkService twinkService;

    private HttpServer httpServer;
    private ExecutorService executor;

    public VelocityBridge(JavaPlugin plugin, MainConfig mainConfig, AuthConfig authConfig,
                          AccountManager accountManager,
                          LoginConfirmationManager confirmationManager, TwinkService twinkService) {
        this.plugin = plugin;
        this.mainConfig = mainConfig;
        this.authConfig = authConfig;
        this.accountManager = accountManager;
        this.confirmationManager = confirmationManager;
        this.twinkService = twinkService;
    }

    @FunctionalInterface
    private interface Endpoint {
        JsonObject handle(JsonObject request) throws Exception;
    }

    public synchronized boolean start() {
        if (!mainConfig.isVelocityMode()) {
            return false;
        }

        MainConfig.Velocity settings = mainConfig.module.auth.velocity;
        if (settings.secret == null || settings.secret.isBlank()) {
            plugin.getLogger().warning("module.auth.velocity.secret не задан, API для Velocity не запущено");
            return false;
        }

        if (!settings.useTls && !isLoopbackHost(settings.host)) {
            plugin.getLogger().warning("API для Velocity слушает нелокальный адрес " + settings.host + ":" + settings.port
                    + " без TLS (module.auth.velocity.use-tls: false). Секрет передаётся в открытом виде!");
        }

        try {
            executor = Executors.newCachedThreadPool(runnable -> {
                Thread thread = new Thread(runnable, "CaAuth-Velocity-API");
                thread.setDaemon(true);
                return thread;
            });
            InetSocketAddress bind = new InetSocketAddress(settings.host, settings.port);
            if (settings.useTls) {
                HttpsServer https = HttpsServer.create(bind, 0);
                https.setHttpsConfigurator(new HttpsConfigurator(loadSslContext(settings.keystorePath, settings.keystorePassword)));
                httpServer = https;
            } else {
                httpServer = HttpServer.create(bind, 0);
            }
            httpServer.createContext("/check", endpoint(this::check));
            httpServer.createContext("/bind/code", endpoint(this::bindCode));
            httpServer.createContext("/bind/status", endpoint(this::bindStatus));
            httpServer.createContext("/confirm", endpoint(this::confirm));
            httpServer.createContext("/cancel", endpoint(this::cancel));
            httpServer.createContext("/twink/redeem", endpoint(this::redeemTwink));
            httpServer.setExecutor(executor);
            httpServer.start();
            plugin.getLogger().info("API для Velocity запущено на " + settings.host + ":" + settings.port
                    + (settings.useTls ? " (HTTPS)" : " (HTTP)"));
            return true;
        } catch (Exception e) {
            plugin.getLogger().severe("Не удалось запустить API для Velocity: " + e.getMessage());
            stop();
            return false;
        }
    }

    public synchronized void reload() {
        stop();
        start();
    }

    public synchronized void stop() {
        if (httpServer != null) {
            httpServer.stop(0);
            httpServer = null;
        }
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }

    private static boolean isLoopbackHost(String host) {
        if (host == null) return false;
        String h = host.trim().toLowerCase();
        return h.equals("127.0.0.1") || h.equals("localhost") || h.equals("::1");
    }

    private static SSLContext loadSslContext(String keystorePath, String keystorePassword) throws Exception {
        if (keystorePath == null || keystorePath.isBlank()) {
            throw new IllegalArgumentException("module.auth.velocity.keystore-path не задан при включённом use-tls");
        }
        char[] pass = keystorePassword == null ? new char[0] : keystorePassword.toCharArray();
        String type = keystorePath.toLowerCase().endsWith(".jks") ? "JKS" : "PKCS12";
        KeyStore ks = KeyStore.getInstance(type);
        try (InputStream in = Files.newInputStream(Path.of(keystorePath))) {
            ks.load(in, pass);
        }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, pass);
        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(kmf.getKeyManagers(), null, null);
        return ssl;
    }

    private JsonObject check(JsonObject request) {
        UUID uuid = uuid(request);
        String name = string(request, "name");
        String ip = string(request, "ip");

        JsonObject response = new JsonObject();
        response.addProperty("timeoutSeconds", confirmationManager.getTimeoutSeconds());

        if (!accountManager.isAccountBound(uuid)) {
            boolean twinkInvite = twinkService.hasActiveInvite(name);
            response.addProperty("hasTwinkInvite", twinkInvite);
            response.addProperty("suggestTwink", !twinkInvite && accountManager.hasOtherBoundAccountAtIp(uuid, ip));
            response.addProperty("action", "BIND");
            return response;
        }

        accountManager.updatePlayerName(uuid, name);

        BindingType type = accountManager.getBindingType(uuid);
        response.addProperty("type", type != null ? type.getId() : null);
        response.addProperty("action", needsConfirmation(uuid, ip) ? "CONFIRM" : "ALLOW");
        return response;
    }

    private JsonObject redeemTwink(JsonObject request) {
        UUID uuid = uuid(request);
        String ip = string(request, "ip");

        TwinkService.RedeemResult result = twinkService.redeem(uuid, string(request, "name"), string(request, "code"));
        if (result.status() == TwinkService.RedeemStatus.BOUND) {
            stamp(uuid, ip);
        }

        JsonObject response = new JsonObject();
        response.addProperty("result", result.status().name());
        response.addProperty("minutes", result.lockedMinutes());
        return response;
    }

    private JsonObject bindCode(JsonObject request) {
        UUID uuid = uuid(request);

        JsonObject response = new JsonObject();
        if (accountManager.isAccountBound(uuid)) {
            response.addProperty("bound", true);
            return response;
        }

        response.addProperty("bound", false);
        response.addProperty("code", accountManager.generateVerificationCode(uuid, string(request, "name")));
        return response;
    }

    private JsonObject bindStatus(JsonObject request) {
        UUID uuid = uuid(request);
        String ip = string(request, "ip");

        boolean bound = accountManager.isAccountBound(uuid);
        if (bound) {
            stamp(uuid, ip);
        }

        boolean twinkInvite = !bound && request.has("name")
                && twinkService.hasActiveInvite(request.get("name").getAsString());

        JsonObject response = new JsonObject();
        response.addProperty("bound", bound);
        response.addProperty("twink", twinkInvite);
        return response;
    }

    private JsonObject confirm(JsonObject request) throws Exception {
        UUID uuid = uuid(request);
        String name = string(request, "name");
        String ip = string(request, "ip");
        String requestId = optionalString(request, "requestId");

        ExternalResult result = confirmationManager.requestExternalConfirmation(uuid, name, requestId).get();
        if (result == ExternalResult.CONFIRMED) {
            stamp(uuid, ip);
        }

        JsonObject response = new JsonObject();
        response.addProperty("result", result.name());
        return response;
    }

    private JsonObject cancel(JsonObject request) {
        confirmationManager.cancelExternal(uuid(request), optionalString(request, "requestId"));

        JsonObject response = new JsonObject();
        response.addProperty("ok", true);
        return response;
    }

    private boolean needsConfirmation(UUID uuid, String ip) {
        if (!authConfig.bots.loginConfirmation.enabled) {
            return false;
        }
        if (!ip.equals(accountManager.getLastConfirmedIp(uuid))) {
            return true;
        }

        long intervalSeconds = Math.max(0, authConfig.bots.loginConfirmation.intervalHours) * 3600L;
        if (intervalSeconds == 0) {
            return true;
        }

        long elapsed = System.currentTimeMillis() / 1000L - accountManager.getLastConfirmedAt(uuid);
        return elapsed >= intervalSeconds;
    }

    private void stamp(UUID uuid, String ip) {
        accountManager.markConfirmed(uuid, ip);
    }

    private HttpHandler endpoint(Endpoint endpoint) {
        return exchange -> {
            try {
                if (!"POST".equals(exchange.getRequestMethod())) {
                    respond(exchange, 405, error("method not allowed"));
                    return;
                }
                if (!authorized(exchange)) {
                    respond(exchange, 401, error("unauthorized"));
                    return;
                }

                byte[] body = exchange.getRequestBody().readNBytes(MAX_BODY_BYTES + 1);
                if (body.length > MAX_BODY_BYTES) {
                    respond(exchange, 413, error("payload too large"));
                    return;
                }

                JsonObject request;
                try {
                    request = JsonParser.parseString(new String(body, StandardCharsets.UTF_8)).getAsJsonObject();
                } catch (RuntimeException e) {
                    respond(exchange, 400, error("invalid json"));
                    return;
                }

                try {
                    respond(exchange, 200, endpoint.handle(request));
                } catch (IllegalArgumentException e) {
                    respond(exchange, 400, error(e.getMessage()));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    respond(exchange, 503, error("interrupted"));
                } catch (Exception e) {
                    plugin.getLogger().warning("Ошибка в API для Velocity (" + exchange.getRequestURI().getPath() + "): " + e);
                    respond(exchange, 500, error("internal error"));
                }
            } catch (IOException e) {
                plugin.getLogger().fine("Ошибка ответа API для Velocity: " + e.getMessage());
            } finally {
                exchange.close();
            }
        };
    }

    private boolean authorized(HttpExchange exchange) {
        String currentSecret = mainConfig.module.auth.velocity.secret;
        if (currentSecret == null || currentSecret.isBlank()) {
            return false;
        }
        String provided = exchange.getRequestHeaders().getFirst(SECRET_HEADER);
        return provided != null && MessageDigest.isEqual(
                provided.getBytes(StandardCharsets.UTF_8),
                currentSecret.getBytes(StandardCharsets.UTF_8));
    }

    private String optionalString(JsonObject request, String key) {
        if (!request.has(key) || request.get(key).isJsonNull() || !request.get(key).isJsonPrimitive()) {
            return null;
        }
        String value = request.get(key).getAsString();
        return value.isBlank() ? null : value;
    }

    private void respond(HttpExchange exchange, int status, JsonObject body) throws IOException {
        byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private JsonObject error(String message) {
        JsonObject body = new JsonObject();
        body.addProperty("error", message);
        return body;
    }

    private String string(JsonObject request, String key) {
        if (!request.has(key) || !request.get(key).isJsonPrimitive()) {
            throw new IllegalArgumentException("missing field: " + key);
        }
        String value = request.get(key).getAsString();
        if (value.isBlank()) {
            throw new IllegalArgumentException("empty field: " + key);
        }
        return value;
    }

    private UUID uuid(JsonObject request) {
        try {
            return UUID.fromString(string(request, "uuid"));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("invalid uuid");
        }
    }
}