package z.caAuth.banking;

import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;
import z.caAuth.config.MainConfig;

import java.security.SecureRandom;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

public class BankService {

    public enum Status { OK, UNAVAILABLE, NO_CARD, RECIPIENT_NOT_FOUND, OWN_CARD, INVALID_AMOUNT, INSUFFICIENT, ERROR }

    public record Overview(Status status, String cardId, double balance) {
    }

    public record Quote(Status status, String cardId, String recipientName, int amount, double feePercent,
                        double fee, double total, double balance) {
    }

    public record PendingTransfer(UUID owner, String cardId, int amount, double feePercent) {
    }

    private record StoredTransfer(PendingTransfer pending, long expiresAtMillis) {
    }

    private static final int MAX_AMOUNT = 1_000_000;
    private static final long TOKEN_TTL_MILLIS = 5 * 60_000L;
    private static final int TOKEN_LENGTH = 12;
    private static final String TOKEN_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";

    private final JavaPlugin plugin;
    private final MainConfig mainConfig;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, StoredTransfer> pendingTransfers = new ConcurrentHashMap<>();

    public BankService(JavaPlugin plugin, MainConfig mainConfig) {
        this.plugin = plugin;
        this.mainConfig = mainConfig;
    }

    public boolean isAvailable() {
        return mainConfig.module.banking.enabled && plugin.getServer().getPluginManager().isPluginEnabled("CalistoBanking");
    }

    public static int parseAmount(String raw) {
        if (raw == null) {
            return -1;
        }
        String digits = raw.trim().replace(" ", "");
        if (digits.isEmpty() || digits.length() > 7 || !digits.chars().allMatch(Character::isDigit)) {
            return -1;
        }
        int value = Integer.parseInt(digits);
        return value >= 1 && value <= MAX_AMOUNT ? value : -1;
    }

    public static String format(double value) {
        if (Math.abs(value - Math.rint(value)) < 0.005) {
            return String.valueOf((long) Math.rint(value));
        }
        return String.format(java.util.Locale.ROOT, "%.2f", value);
    }

    public String issueTransferToken(UUID owner, BankService.Quote quote) {
        long now = System.currentTimeMillis();
        pruneExpiredTokens(now);
        PendingTransfer pending = new PendingTransfer(owner, quote.cardId(), quote.amount(), quote.feePercent());
        StoredTransfer stored = new StoredTransfer(pending, now + TOKEN_TTL_MILLIS);
        while (true) {
            String token = generateToken();
            if (pendingTransfers.putIfAbsent(token, stored) == null) {
                return token;
            }
        }
    }

    public PendingTransfer consumeTransferToken(UUID owner, String token) {
        long now = System.currentTimeMillis();
        StoredTransfer stored = token == null ? null : pendingTransfers.remove(token);
        pruneExpiredTokens(now);
        if (stored == null || owner == null || stored.expiresAtMillis() <= now) {
            return null;
        }
        PendingTransfer pending = stored.pending();
        return pending.owner() != null && pending.owner().equals(owner) ? pending : null;
    }

    private void pruneExpiredTokens(long now) {
        pendingTransfers.entrySet().removeIf(entry -> entry.getValue().expiresAtMillis() <= now);
    }

    private String generateToken() {
        StringBuilder sb = new StringBuilder(TOKEN_LENGTH);
        for (int i = 0; i < TOKEN_LENGTH; i++) {
            sb.append(TOKEN_ALPHABET.charAt(random.nextInt(TOKEN_ALPHABET.length())));
        }
        return sb.toString();
    }

    public CompletableFuture<Overview> overview(UUID owner) {
        return sync(() -> isAvailable()
                ? BankHook.overview(plugin, owner)
                : new Overview(Status.UNAVAILABLE, null, 0), new Overview(Status.ERROR, null, 0));
    }

    public CompletableFuture<Quote> quote(UUID owner, String recipient, int amount) {
        return sync(() -> isAvailable()
                ? BankHook.quote(plugin, owner, recipient, amount)
                : failed(Status.UNAVAILABLE), failed(Status.ERROR));
    }

    public CompletableFuture<Quote> transfer(UUID owner, String cardId, int amount, String source) {
        return sync(() -> isAvailable()
                ? BankHook.transfer(plugin, owner, cardId, amount, source)
                : failed(Status.UNAVAILABLE), failed(Status.ERROR));
    }

    public CompletableFuture<Quote> transfer(UUID owner, PendingTransfer pending, String source) {
        if (owner == null || pending == null || !owner.equals(pending.owner())) {
            return sync(() -> failed(Status.ERROR), failed(Status.ERROR));
        }
        return sync(() -> isAvailable()
                ? BankHook.transfer(plugin, owner, pending.cardId(), pending.amount(), pending.feePercent(), source)
                : failed(Status.UNAVAILABLE), failed(Status.ERROR));
    }

    private Quote failed(Status status) {
        return new Quote(status, null, null, 0, 0, 0, 0, 0);
    }

    private <T> CompletableFuture<T> sync(Supplier<T> task, T fallback) {
        CompletableFuture<T> future = new CompletableFuture<>();
        try {
            Bukkit.getScheduler().runTask(plugin, () -> {
                T result;
                try {
                    result = task.get();
                } catch (Throwable error) {
                    plugin.getLogger().warning("Ошибка банковской операции: " + error.getMessage());
                    result = fallback;
                }
                completeAsync(future, result);
            });
        } catch (Exception error) {
            completeAsync(future, fallback);
        }
        return future;
    }

    private <T> void completeAsync(CompletableFuture<T> future, T result) {
        try {
            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> future.complete(result));
        } catch (Exception ignored) {
            CompletableFuture.runAsync(() -> future.complete(result));
        }
    }
}
