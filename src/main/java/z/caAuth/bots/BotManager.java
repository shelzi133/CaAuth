package z.caAuth.bots;

import org.bukkit.Bukkit;
import z.caAuth.CaAuth;
import org.telegram.telegrambots.bots.DefaultBotOptions;
import org.telegram.telegrambots.meta.TelegramBotsApi;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.generics.BotSession;
import org.telegram.telegrambots.updatesreceivers.DefaultBotSession;
import z.caAuth.account.BindingType;
import z.caAuth.banking.BankService;
import z.caAuth.privates.PrivateBotMenu;
import z.caAuth.binding.BindingService;
import z.caAuth.binding.PasswordService;
import z.caAuth.binding.TwinkService;
import z.caAuth.bots.discord.DiscordBot;
import z.caAuth.bots.telegram.TelegramBot;
import z.caAuth.config.AuthConfig;
import z.caAuth.config.DiscordBotMessages;
import z.caAuth.config.MainConfig;
import z.caAuth.config.PrivateBotMessages;
import z.caAuth.config.RolesConfig;
import z.caAuth.config.SkinsBotMessages;
import z.caAuth.config.SkinsConfig;
import z.caAuth.config.TelegramBotMessages;
import z.caAuth.login.LoginConfirmationManager;
import z.caAuth.skins.SkinService;
import z.caAuth.titul.TitulService;
import z.caAuth.reports.ReportService;

import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;

public class BotManager {

    public enum Result {
        OK,
        AUTH_DISABLED,
        BOT_DISABLED,
        TOKEN_MISSING,
        ALREADY_RUNNING,
        NOT_RUNNING,
        BUSY,
        FAILED
    }

    private static final long TELEGRAM_STOP_TIMEOUT_MS = 5_000;

    private final CaAuth plugin;
    private final AuthConfig authConfig;
    private final MainConfig mainConfig;
    private final LoginConfirmationManager loginConfirmationManager;
    private final TelegramBotMessages telegramBotMessages;
    private final DiscordBotMessages discordBotMessages;
    private final RolesConfig rolesConfig;
    private final BindingService bindingService;
    private final PasswordService passwordService;
    private final TwinkService twinkService;
    private final SkinService skinService;
    private final SkinsConfig skinsConfig;
    private final SkinsBotMessages skinsBot;
    private final BankService bankService;
    private final PrivateBotMenu privateMenu;
    private final PrivateBotMessages privateMessages;
    private final TitulService titulService;
    private final ReportService reports;

    private final ReentrantLock discordLock = new ReentrantLock();
    private final ReentrantLock telegramLock = new ReentrantLock();

    private volatile DiscordBot discordBot;
    private volatile TelegramBot telegramBot;
    private volatile BotSession telegramBotSession;

    public BotManager(CaAuth plugin, AuthConfig authConfig, LoginConfirmationManager loginConfirmationManager,
                      TelegramBotMessages telegramBotMessages, DiscordBotMessages discordBotMessages,
                      RolesConfig rolesConfig, BindingService bindingService, PasswordService passwordService,
                      TwinkService twinkService, MainConfig mainConfig, SkinService skinService, SkinsConfig skinsConfig,
                      SkinsBotMessages skinsBot, BankService bankService, TitulService titulService, ReportService reports) {
        this.bankService = bankService;
        this.privateMessages = new PrivateBotMessages(plugin);
        this.privateMenu = PrivateBotMenu.connect(plugin, bindingService, mainConfig, privateMessages);
        this.titulService = titulService;
        this.reports = reports;
        this.plugin = plugin;
        this.authConfig = authConfig;
        this.loginConfirmationManager = loginConfirmationManager;
        this.telegramBotMessages = telegramBotMessages;
        this.discordBotMessages = discordBotMessages;
        this.rolesConfig = rolesConfig;
        this.bindingService = bindingService;
        this.passwordService = passwordService;
        this.twinkService = twinkService;
        this.mainConfig = mainConfig;
        this.skinService = skinService;
        this.skinsConfig = skinsConfig;
        this.skinsBot = skinsBot;
    }

    public boolean reloadPrivateMessages() {
        return privateMessages.reload();
    }

    public void startBots() {
        if (!mainConfig.module.auth.enabled) {
            plugin.getLogger().severe("Модуль auth выключен");
            return;
        }
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> startWithRetry(BindingType.DISCORD));
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> startWithRetry(BindingType.TELEGRAM));
    }

    private void startWithRetry(BindingType platform) {
        if (startBot(platform) == Result.FAILED) {
            scheduleRetry(platform, 1);
        }
    }

    private void scheduleRetry(BindingType platform, int attempt) {
        AuthConfig.Proxy proxy = authConfig.proxy;
        if (!BotProxy.appliesTo(proxy, platform) || attempt > proxy.retryAttempts) {
            return;
        }
        long delaySeconds = Math.max(1, proxy.retryDelaySeconds);
        plugin.getLogger().warning("Повторный запуск " + platform.getId() + " бота через "
                + delaySeconds + " сек. (попытка " + attempt + " из " + proxy.retryAttempts + ")");
        Bukkit.getScheduler().runTaskLaterAsynchronously(plugin, () -> {
            if (!plugin.isEnabled()) {
                return;
            }
            Result result = startBot(platform);
            if (result == Result.FAILED || result == Result.BUSY) {
                scheduleRetry(platform, attempt + 1);
            }
        }, delaySeconds * 20L);
    }

    public void stopBots() {
        discordLock.lock();
        try {
            stopDiscord();
        } finally {
            discordLock.unlock();
        }
        telegramLock.lock();
        try {
            stopTelegram();
        } finally {
            telegramLock.unlock();
        }
    }

    public Result startBot(BindingType platform) {
        ReentrantLock lock = lockOf(platform);
        if (!lock.tryLock()) {
            return Result.BUSY;
        }
        try {
            Result check = checkConfig(platform);
            if (check != Result.OK) {
                return check;
            }
            if (isRunning(platform)) {
                return Result.ALREADY_RUNNING;
            }
            return launch(platform) ? Result.OK : Result.FAILED;
        } finally {
            lock.unlock();
        }
    }

    public Result stopBot(BindingType platform) {
        ReentrantLock lock = lockOf(platform);
        if (!lock.tryLock()) {
            return Result.BUSY;
        }
        try {
            if (!isRunning(platform)) {
                return Result.NOT_RUNNING;
            }
            halt(platform);
            return isRunning(platform) ? Result.FAILED : Result.OK;
        } finally {
            lock.unlock();
        }
    }

    public Result restartBot(BindingType platform) {
        ReentrantLock lock = lockOf(platform);
        if (!lock.tryLock()) {
            return Result.BUSY;
        }
        try {
            Result check = checkConfig(platform);
            if (check != Result.OK) {
                return check;
            }
            halt(platform);
            return launch(platform) ? Result.OK : Result.FAILED;
        } finally {
            lock.unlock();
        }
    }

    public boolean isRunning(BindingType platform) {
        return platform == BindingType.DISCORD ? isDiscordRunning() : isTelegramRunning();
    }

    public boolean isDiscordRunning() {
        DiscordBot bot = discordBot;
        return bot != null && bot.isRunning();
    }

    public boolean isTelegramRunning() {
        BotSession session = telegramBotSession;
        return telegramBot != null && session != null && session.isRunning();
    }

    private ReentrantLock lockOf(BindingType platform) {
        return platform == BindingType.DISCORD ? discordLock : telegramLock;
    }

    private Result checkConfig(BindingType platform) {
        if (!mainConfig.module.auth.enabled) {
            return Result.AUTH_DISABLED;
        }
        boolean enabled;
        String token;
        if (platform == BindingType.DISCORD) {
            enabled = authConfig.bots.discord.enabled;
            token = authConfig.bots.discord.token;
        } else {
            enabled = authConfig.bots.telegram.enabled;
            token = authConfig.bots.telegram.token;
        }
        if (!enabled) {
            return Result.BOT_DISABLED;
        }
        if (token == null || token.isBlank()) {
            return Result.TOKEN_MISSING;
        }
        return Result.OK;
    }

    private boolean launch(BindingType platform) {
        boolean launched = platform == BindingType.DISCORD ? launchDiscord() : launchTelegram();
        return launched && isRunning(platform);
    }

    private void halt(BindingType platform) {
        if (platform == BindingType.DISCORD) {
            stopDiscord();
        } else {
            stopTelegram();
        }
    }

    private boolean launchDiscord() {
        DiscordBot bot = null;
        try {
            bot = new DiscordBot(plugin, bindingService, passwordService, twinkService, discordBotMessages, rolesConfig,
                    loginConfirmationManager,
                    authConfig.bots.discord.token,
                    authConfig.bots.discord.guildId,
                    authConfig, skinService, skinsConfig, skinsBot, bankService, titulService, privateMenu,
                    reports.config().captureDiscordEvidence);
            bot.start();
            if (!bot.isRunning()) {
                bot.stop();
                return false;
            }
            discordBot = bot;
            bot.attachReports(reports);
            loginConfirmationManager.registerBot(bot);
            return true;
        } catch (Exception e) {
            plugin.getLogger().severe("Не удалось запустить Discord бота: " + e.getMessage());
            e.printStackTrace();
            if (bot != null) {
                try {
                    bot.stop();
                } catch (Exception ignored) {
                }
            }
            return false;
        }
    }

    private boolean launchTelegram() {
        try {
            DefaultBotOptions options = new DefaultBotOptions();
            org.apache.http.client.config.RequestConfig requestConfig =
                    org.apache.http.client.config.RequestConfig.custom()
                            .setConnectTimeout(15_000)
                            .setConnectionRequestTimeout(15_000)
                            .setSocketTimeout(75_000)
                            .build();
            options.setRequestConfig(requestConfig);

            AuthConfig.Proxy proxy = authConfig.proxy;
            AuthConfig.Proxy activeProxy = null;
            if (BotProxy.appliesTo(proxy, BindingType.TELEGRAM)) {
                String rawType = proxy.type == null ? "" : proxy.type.trim().toUpperCase(java.util.Locale.ROOT);
                DefaultBotOptions.ProxyType tgProxyType = switch (rawType) {
                    case "SOCKS", "SOCKS5" -> DefaultBotOptions.ProxyType.SOCKS5;
                    case "SOCKS4" -> DefaultBotOptions.ProxyType.SOCKS4;
                    case "HTTP" -> {
                        plugin.getLogger().warning("TelegramBots 6.9.7.1 не поддерживает HTTP-прокси для сокетов JDK; используйте proxy.type: SOCKS5. Запуск Telegram без HTTP-прокси.");
                        yield DefaultBotOptions.ProxyType.NO_PROXY;
                    }
                    default -> {
                        plugin.getLogger().warning("Неизвестный тип прокси для Telegram: '" + proxy.type + "'. Используйте SOCKS5.");
                        yield DefaultBotOptions.ProxyType.NO_PROXY;
                    }
                };
                if (tgProxyType != DefaultBotOptions.ProxyType.NO_PROXY) {
                    options.setProxyHost(proxy.host);
                    options.setProxyPort(proxy.port);
                    options.setProxyType(tgProxyType);
                    BotProxy.installAuthenticator(proxy);
                    activeProxy = proxy;
                    plugin.getLogger().info("Telegram бот запускается через прокси "
                            + proxy.host + ":" + proxy.port + " (" + tgProxyType + ")");
                }
            }
            TelegramBot bot = new TelegramBot(plugin, bindingService, passwordService, twinkService, telegramBotMessages, loginConfirmationManager,
                    authConfig.bots.telegram.token, options, activeProxy, skinService, skinsConfig, skinsBot, bankService, titulService,
                    privateMenu);
            TelegramBotsApi botsApi = new TelegramBotsApi(DefaultBotSession.class);
            BotSession session = botsApi.registerBot(bot);
            telegramBot = bot;
            telegramBotSession = session;
            bot.start();
            loginConfirmationManager.registerBot(bot);
            return true;
        } catch (TelegramApiException e) {
            plugin.getLogger().severe("Не удалось запустить Telegram бота: " + e.getMessage());
            e.printStackTrace();
            stopTelegram();
            return false;
        } catch (Exception e) {
            plugin.getLogger().severe("Ошибка при инициализации Telegram бота: " + e.getMessage());
            e.printStackTrace();
            stopTelegram();
            return false;
        }
    }

    private void stopDiscord() {
        DiscordBot bot = discordBot;
        discordBot = null;
        if (bot == null) {
            return;
        }
        try {
            bot.detachReports();
            bot.stop();
        } catch (Exception e) {
            plugin.getLogger().warning("Ошибка при остановке Discord бота: " + e.getMessage());
        }
    }

    private void stopTelegram() {
        TelegramBot bot = telegramBot;
        telegramBot = null;
        if (bot != null) {
            try {
                bot.stop();
            } catch (Exception e) {
                plugin.getLogger().warning("Ошибка при остановке Telegram бота: " + e.getMessage());
            }
        }
        BotSession session = telegramBotSession;
        if (session != null) {
            telegramBotSession = null;
            Thread stopper = new Thread(() -> stopSession(session), "CaAuth-Telegram-Stop");
            stopper.setDaemon(true);
            stopper.start();
            try {
                stopper.join(TELEGRAM_STOP_TIMEOUT_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (stopper.isAlive()) {
                stopper.interrupt();
                plugin.getLogger().warning("Telegram сессия не остановилась за "
                        + TELEGRAM_STOP_TIMEOUT_MS + " мс, остановка продолжится в фоне.");
            }
        }
    }

    private void stopSession(BotSession session) {
        try {
            if (session.isRunning()) {
                session.stop();
            }
        } catch (Exception e) {
            plugin.getLogger().warning("Ошибка при остановке Telegram сессии: " + e.getMessage());
        }
    }

    public void checkBotConfiguration() {
        if (authConfig.bots.discord.enabled && (authConfig.bots.discord.token == null || authConfig.bots.discord.token.isBlank())) {
            plugin.getLogger().warning("Discord бот включен, но токен не настроен! Установите токен в config.yml");
        }
        if (authConfig.bots.telegram.enabled && (authConfig.bots.telegram.token == null || authConfig.bots.telegram.token.isBlank())) {
            plugin.getLogger().warning("Telegram бот включен, но токен не настроен! Установите токен в config.yml");
        }
    }

    public boolean requestSkinPng(BindingType type, String bindingId, UUID account, int slot) {
        if (type == null || bindingId == null) {
            return false;
        }
        if (type == BindingType.DISCORD) {
            DiscordBot bot = discordBot;
            return bot != null && bot.requestSkinPng(bindingId, account, slot);
        }
        TelegramBot bot = telegramBot;
        return bot != null && bot.requestSkinPng(bindingId, account, slot);
    }

    public ChatBot getBot(BindingType type) {
        return type == BindingType.DISCORD ? discordBot : telegramBot;
    }

    public void sendBanNotice(BindingType type, String id, String text) {
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            ChatBot bot = getBot(type);
            if (bot != null && bot.isRunning()) bot.sendBanNotice(id, text);
            else plugin.getLogger().warning("Бот " + type + " недоступен для уведомления о бане");
        });
    }

    public DiscordBot getDiscordBot() {
        return discordBot;
    }
}
