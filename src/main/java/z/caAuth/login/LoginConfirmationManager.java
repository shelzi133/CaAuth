package z.caAuth.login;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import z.caAuth.account.AccountManager;
import z.caAuth.account.BindingType;
import z.caAuth.bots.ChatBot;
import z.caAuth.config.AuthConfig;
import z.caAuth.config.AuthMessagesConfig;
import z.caAuth.util.Colors;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

public class LoginConfirmationManager {
    private final JavaPlugin plugin;
    private final AccountManager accountManager;
    private final AuthConfig pluginConfig;
    private final AuthMessagesConfig authMessagesConfig;

    private final Map<BindingType, ChatBot> bots = new ConcurrentHashMap<>();

    private final Set<UUID> preFreeze = ConcurrentHashMap.newKeySet();
    private final Map<String, Pending> pendingByToken = new ConcurrentHashMap<>();
    private final Map<UUID, String> activeTokenByPlayer = new ConcurrentHashMap<>();
    private final Map<String, ExternalPending> externalByToken = new ConcurrentHashMap<>();
    private final Map<UUID, String> externalTokenByPlayer = new ConcurrentHashMap<>();

    public enum ExternalResult {
        CONFIRMED,
        DENIED,
        TIMEOUT,
        UNAVAILABLE,
        CANCELLED
    }

    public LoginConfirmationManager(JavaPlugin plugin, AccountManager accountManager,
                                    AuthConfig pluginConfig, AuthMessagesConfig authMessagesConfig) {
        this.plugin = plugin;
        this.accountManager = accountManager;
        this.pluginConfig = pluginConfig;
        this.authMessagesConfig = authMessagesConfig;
    }

    public void registerBot(ChatBot bot) {
        bots.put(bot.type(), bot);
    }

    public void requestConfirmation(Player player) {
        UUID playerUUID = player.getUniqueId();
        String playerName = player.getName();
        var address = player.getAddress();
        String ip = address == null || address.getAddress() == null ? null : address.getAddress().getHostAddress();
        if (pluginConfig.bots.loginConfirmation.enabled) {
            preFreeze.add(playerUUID);
        }
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                boolean bound;
                try {
                    bound = accountManager.isAccountBoundStrict(playerUUID);
                } catch (z.caAuth.account.AccountRepository.DatabaseUnavailableException e) {
                    plugin.getLogger().warning("БД недоступна при проверке входа игрока " + playerName + ", игрок будет кикнут.");
                    Bukkit.getScheduler().runTask(plugin, () -> {
                        preFreeze.remove(playerUUID);
                        Player online = Bukkit.getPlayer(playerUUID);
                        if (online != null && online.isOnline()) {
                            online.kickPlayer(authMessagesConfig.getLoginConfirmationBotUnavailableKick());
                        }
                    });
                    return;
                }
                if (!bound) {
                    preFreeze.remove(playerUUID);
                    if (accountManager.hasOtherBoundAccountAtIp(playerUUID, ip)) {
                        Bukkit.getScheduler().runTask(plugin, () -> {
                            if (player.isOnline()) Colors.sendMessage(player, authMessagesConfig.binding.twinkSuggestion);
                        });
                    }
                    return;
                }
                accountManager.updatePlayerName(playerUUID, playerName);
                requestConfirmationAsync(playerUUID, playerName, ip);
            } catch (Throwable t) {
                preFreeze.remove(playerUUID);
                throw t;
            }
        });
    }

    private void requestConfirmationAsync(UUID playerUUID, String playerName, String ip) {
        if (!pluginConfig.bots.loginConfirmation.enabled) {
            preFreeze.remove(playerUUID);
            accountManager.rememberLoginIp(playerUUID, ip);
            return;
        }

        long now = System.currentTimeMillis() / 1000L;
        long lastConfirmed = accountManager.getLastConfirmedAt(playerUUID);
        String lastConfirmedIp = accountManager.getLastConfirmedIp(playerUUID);
        long intervalSeconds = Math.max(0, pluginConfig.bots.loginConfirmation.intervalHours) * 3600L;
        boolean sameIp = ip != null && ip.equals(lastConfirmedIp);
        if (sameIp && intervalSeconds > 0 && now - lastConfirmed < intervalSeconds) {
            preFreeze.remove(playerUUID);
            return;
        }

        if (!preFreeze.contains(playerUUID)) {
            return;
        }

        cancelPending(playerUUID);
        preFreeze.add(playerUUID);

        BindingType bindingType = accountManager.getBindingType(playerUUID);
        int timeoutSeconds = getTimeoutSeconds();
        String token = UUID.randomUUID().toString();

        BukkitTask kickTask = Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (pendingByToken.remove(token) == null) {
                return;
            }
            activeTokenByPlayer.remove(playerUUID, token);
            preFreeze.remove(playerUUID);
            Player online = Bukkit.getPlayer(playerUUID);
            if (online != null && online.isOnline()) {
                online.kickPlayer(authMessagesConfig.getLoginConfirmationTimeoutKick());
            }
        }, timeoutSeconds * 20L);

        pendingByToken.put(token, new Pending(playerUUID, kickTask, ip));
        activeTokenByPlayer.put(playerUUID, token);
        preFreeze.remove(playerUUID);

        if (!sendRequest(playerUUID, playerName, token, timeoutSeconds)) {
            plugin.getLogger().warning("Не удалось отправить запрос подтверждения входа игроку "
                    + playerName + " (бот " + bindingType + " недоступен). Игрок будет кикнут.");
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (!token.equals(activeTokenByPlayer.get(playerUUID))) {
                    return;
                }
                cancelPending(playerUUID, token);
                Player online = Bukkit.getPlayer(playerUUID);
                if (online != null && online.isOnline()) {
                    online.kickPlayer(authMessagesConfig.getLoginConfirmationBotUnavailableKick());
                }
            });
            return;
        }

        Bukkit.getScheduler().runTask(plugin, () -> {
            Player online = Bukkit.getPlayer(playerUUID);
            if (online == null || !online.isOnline()) {
                cancelPending(playerUUID, token);
                return;
            }
            if (token.equals(activeTokenByPlayer.get(playerUUID))) {
                Colors.sendMessage(online, bindingType == BindingType.DISCORD
                        ? authMessagesConfig.getLoginConfirmationSentDiscord(timeoutSeconds)
                        : authMessagesConfig.getLoginConfirmationSentTelegram(timeoutSeconds));
            }
        });
    }

    public CompletableFuture<ExternalResult> requestExternalConfirmation(UUID playerUUID, String playerName) {
        return requestExternalConfirmation(playerUUID, playerName, null);
    }

    public CompletableFuture<ExternalResult> requestExternalConfirmation(UUID playerUUID, String playerName, String requestId) {
        cancelExternal(playerUUID, null);

        int timeoutSeconds = getTimeoutSeconds();
        String token = UUID.randomUUID().toString();

        CompletableFuture<ExternalResult> future = new CompletableFuture<ExternalResult>()
                .completeOnTimeout(ExternalResult.TIMEOUT, timeoutSeconds, TimeUnit.SECONDS);
        externalByToken.put(token, new ExternalPending(playerUUID, requestId, future));
        externalTokenByPlayer.put(playerUUID, token);
        future.whenComplete((result, error) -> {
            externalByToken.remove(token);
            externalTokenByPlayer.remove(playerUUID, token);
        });

        if (!sendRequest(playerUUID, playerName, token, timeoutSeconds)) {
            plugin.getLogger().warning("Не удалось отправить запрос подтверждения входа игроку "
                    + playerName + " (бот " + accountManager.getBindingType(playerUUID) + " недоступен).");
            future.complete(ExternalResult.UNAVAILABLE);
        }

        return future;
    }

    public int getTimeoutSeconds() {
        return Math.max(5, pluginConfig.bots.loginConfirmation.timeoutSeconds);
    }

    private boolean sendRequest(UUID playerUUID, String playerName, String token, int timeoutSeconds) {
        BindingType bindingType = accountManager.getBindingType(playerUUID);
        if (bindingType == null) {
            return false;
        }
        ChatBot bot = bots.get(bindingType);
        return bot != null && bot.isRunning()
                && bot.sendLoginConfirmation(accountManager.getBindingId(playerUUID), playerName, token, timeoutSeconds);
    }

    public void cancelExternal(UUID playerUUID) {
        cancelExternal(playerUUID, null);
    }

    public void cancelExternal(UUID playerUUID, String requestId) {
        String token = externalTokenByPlayer.get(playerUUID);
        if (token == null) {
            return;
        }
        ExternalPending pending = externalByToken.get(token);
        if (pending != null) {
            if (requestId != null && !requestId.isBlank() && pending.requestId != null
                    && !requestId.equals(pending.requestId)) {
                return;
            }
            pending.future.complete(ExternalResult.CANCELLED);
        }
    }

    public void confirm(String token) {
        ExternalPending external = externalByToken.get(token);
        if (external != null) {
            external.future.complete(ExternalResult.CONFIRMED);
            return;
        }

        Pending pending = pendingByToken.remove(token);
        if (pending == null) {
            return;
        }
        activeTokenByPlayer.remove(pending.playerUUID, token);

        pending.kickTask.cancel();
        accountManager.markConfirmed(pending.playerUUID, pending.ip);
        Bukkit.getScheduler().runTask(plugin, () -> {
            Player player = Bukkit.getPlayer(pending.playerUUID);
            if (player != null && player.isOnline()) {
                Colors.sendMessage(player, authMessagesConfig.getLoginConfirmationConfirmed());
            }
        });
    }

    public void deny(String token) {
        ExternalPending external = externalByToken.get(token);
        if (external != null) {
            external.future.complete(ExternalResult.DENIED);
            return;
        }

        Pending pending = pendingByToken.remove(token);
        if (pending == null) {
            return;
        }
        activeTokenByPlayer.remove(pending.playerUUID, token);

        Bukkit.getScheduler().runTask(plugin, () -> {
            pending.kickTask.cancel();
            Player player = Bukkit.getPlayer(pending.playerUUID);
            if (player != null && player.isOnline()) {
                player.kickPlayer(authMessagesConfig.getLoginConfirmationDeniedKick());
            }
        });
    }

    public boolean isPending(UUID playerUUID) {
        return preFreeze.contains(playerUUID) || activeTokenByPlayer.containsKey(playerUUID);
    }

    public void cancelPending(UUID playerUUID) {
        preFreeze.remove(playerUUID);
        String token = activeTokenByPlayer.remove(playerUUID);
        if (token == null) {
            return;
        }
        Pending pending = pendingByToken.remove(token);
        if (pending != null) {
            pending.kickTask.cancel();
        }
    }

    private void cancelPending(UUID playerUUID, String expectedToken) {
        preFreeze.remove(playerUUID);
        if (!activeTokenByPlayer.remove(playerUUID, expectedToken)) {
            return;
        }
        Pending pending = pendingByToken.remove(expectedToken);
        if (pending != null) {
            pending.kickTask.cancel();
        }
    }

    private static final class ExternalPending {
        final UUID playerUUID;
        final String requestId;
        final CompletableFuture<ExternalResult> future;

        ExternalPending(UUID playerUUID, String requestId, CompletableFuture<ExternalResult> future) {
            this.playerUUID = playerUUID;
            this.requestId = requestId;
            this.future = future;
        }
    }

    private static final class Pending {
        final UUID playerUUID;
        final BukkitTask kickTask;

        final String ip;

        Pending(UUID playerUUID, BukkitTask kickTask, String ip) {
            this.ip = ip;
            this.playerUUID = playerUUID;
            this.kickTask = kickTask;
        }
    }
}