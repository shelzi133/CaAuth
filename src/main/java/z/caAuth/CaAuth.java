package z.caAuth;

import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.java.JavaPlugin;
import revxrsal.commands.Lamp;
import revxrsal.commands.bukkit.BukkitLamp;
import revxrsal.commands.bukkit.actor.BukkitCommandActor;
import z.caAuth.account.AccountManager;
import z.caAuth.account.BindingType;
import z.caAuth.account.AccountRepository;
import z.caAuth.account.RegisteredPlayerNames;
import z.caAuth.admin.AdminAccounts;
import z.caAuth.banking.BankService;
import z.caAuth.binding.BindingLookup;
import z.caAuth.binding.BindingService;
import z.caAuth.binding.CodeAttemptLimiter;
import z.caAuth.binding.PasswordService;
import z.caAuth.binding.PlayerKicker;
import z.caAuth.binding.TwinkService;
import z.caAuth.bots.BotManager;
import z.caAuth.bots.discord.DiscordModeration;
import z.caAuth.bots.discord.role.ActiveRoleService;
import z.caAuth.bots.discord.role.ActiveRoleSyncScheduler;
import z.caAuth.commands.ActivityPlayerCommand;
import z.caAuth.commands.BindingCommand;
import z.caAuth.commands.CaAuthCommand;
import z.caAuth.commands.CommandExceptionHandler;
import z.caAuth.commands.SkinsCommand;
import z.caAuth.commands.UnbindCommand;
import z.caAuth.config.AuthConfig;
import z.caAuth.config.AuthMessagesConfig;
import z.caAuth.config.ConfigLoader;
import z.caAuth.config.DiscordBotMessages;
import z.caAuth.config.MainConfig;
import z.caAuth.config.FpConfig;
import z.caAuth.config.FpMessages;
import z.caAuth.config.RolesConfig;
import z.caAuth.config.SkinsBotMessages;
import z.caAuth.config.SkinsConfig;
import z.caAuth.config.TelegramBotMessages;
import z.caAuth.config.ReportsConfig;
import z.caAuth.reports.ReportService;
import z.caAuth.integration.flectone.FlectoneModerationListener;
import z.caAuth.integration.luckperms.LuckPermsRoleListener;
import z.caAuth.integration.plan.PlanHook;
import z.caAuth.integration.plan.PlaytimeProvider;
import z.caAuth.integration.velocity.VelocityClient;
import z.caAuth.integration.velocity.VelocityBridge;
import z.caAuth.login.LoginConfirmationFreezeListener;
import z.caAuth.login.LoginConfirmationListener;
import z.caAuth.login.LoginConfirmationManager;
import z.caAuth.skins.SkinService;
import z.caAuth.skins.SkinsGui;
import z.caAuth.titul.TitulService;

import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class CaAuth extends JavaPlugin {

    private MainConfig mainConfig;
    private volatile FpConfig fpConfig;
    private volatile FpMessages fpMessages;
    private AuthConfig authConfig;
    private AuthMessagesConfig authMessagesConfig;
    private TelegramBotMessages telegramBotMessages;
    private DiscordBotMessages discordBotMessages;
    private RolesConfig rolesConfig;
    private SkinsConfig skinsConfig;
    private SkinsBotMessages skinsBotMessages;
    private ReportsConfig reportsConfig;
    private ReportService reportService;

    private AccountRepository accountRepository;
    private AccountManager accountManager;
    private BindingService bindingService;
    private PasswordService passwordService;
    private TwinkService twinkService;
    private LoginConfirmationManager loginConfirmationManager;
    private SkinService skinService;
    private SkinsGui skinsGui;

    private BotManager botManager;
    private volatile FlectoneModerationListener flectoneModerationListener;
    private TitulService titulService;
    private VelocityClient velocityClient;
    private VelocityBridge velocityBridge;
    private LoginConfirmationListener loginConfirmationListener;
    private LuckPermsRoleListener luckPermsRoleListener;
    private ActiveRoleService activeRoleService;
    private final java.util.concurrent.atomic.AtomicBoolean planHooked = new java.util.concurrent.atomic.AtomicBoolean();

    @Override
    public void onEnable() {
        Logger.getLogger("org.telegram.telegrambots.updatesreceivers.DefaultBotSession").setLevel(Level.OFF);

        try {
            loadConfigs();
        } catch (IllegalStateException e) {
            getLogger().log(Level.SEVERE, e.getMessage(), e.getCause());
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        initServices();
        startBots();
        registerCommands();
        registerListeners();
        hookPlanNextTick();

        getLogger().info("CaAuth включен!");
    }

    @Override
    public void onDisable() {
        if (flectoneModerationListener != null) {
            flectoneModerationListener.close();
        }
        if (luckPermsRoleListener != null) {
            luckPermsRoleListener.close();
        }
        if (velocityBridge != null) {
            velocityBridge.stop();
        }
        if (velocityClient != null) {
            velocityClient.close();
        }
        if (botManager != null) {
            botManager.stopBots();
        }
        if (reportService != null) reportService.close();
        if (accountRepository != null) {
            accountRepository.close();
        }
        getLogger().info("CaAuth выключен!");
    }

    private void loadConfigs() {
        mainConfig = ConfigLoader.load(this, MainConfig.class, "config.yml");
        reloadFlectone();
        authConfig = ConfigLoader.load(this, AuthConfig.class, "auth/auth-config.yml");
        authMessagesConfig = ConfigLoader.load(this, AuthMessagesConfig.class, "auth/auth-messages.yml");
        rolesConfig = ConfigLoader.load(this, RolesConfig.class, "bots/roles.yml");
        skinsConfig = ConfigLoader.load(this, SkinsConfig.class, "skins/skins-config.yml");
        skinsBotMessages = ConfigLoader.load(this, SkinsBotMessages.class, "bots/messages.yml");
        reportsConfig = ConfigLoader.load(this, ReportsConfig.class, "reports/reports.yml");
        telegramBotMessages = new TelegramBotMessages(this);
        discordBotMessages = new DiscordBotMessages(this);
    }

    private void reloadFlectone() {
        FpConfig config = ConfigLoader.load(this, FpConfig.class, "module/flectonepulse/fp-config.yml");
        FpMessages messages = ConfigLoader.load(this, FpMessages.class, "module/flectonepulse/fp-messages.yml");
        fpConfig = config;
        fpMessages = messages;
    }

    private void initServices() {
        accountRepository = new AccountRepository(getDataFolder(), getLogger(), mainConfig.database);
        accountManager = new AccountManager(accountRepository, authConfig);
        velocityClient = new VelocityClient(mainConfig, getLogger());
        CodeAttemptLimiter attemptLimiter = new CodeAttemptLimiter(authConfig);
        bindingService = new BindingService(accountManager, this, authMessagesConfig,
                attemptLimiter, new PlayerKicker(this, mainConfig, velocityClient), mainConfig);
        twinkService = new TwinkService(accountManager, bindingService, velocityClient, mainConfig, authConfig,
                attemptLimiter);
        passwordService = new PasswordService(bindingService, velocityClient, mainConfig, authConfig);
        loginConfirmationManager = new LoginConfirmationManager(this, accountManager, authConfig, authMessagesConfig);
        skinService = new SkinService(this, accountManager, skinsConfig, mainConfig);
        skinsGui = new SkinsGui(this, skinService, skinsConfig,
                (account, slot) -> botManager.requestSkinPng(accountManager.getBindingType(account),
                        accountManager.getBindingId(account), account, slot), authMessagesConfig);
        titulService = new TitulService(this, mainConfig, skinsBotMessages, accountManager,
                new AdminAccounts(this, mainConfig), type -> botManager.getBot(type));
        DiscordModeration discordModeration = new DiscordModeration(this, () -> mainConfig.module.flectonepulse.enabled, () -> fpConfig, () -> fpMessages, accountManager,
                () -> botManager.getDiscordBot());
        reportService = new ReportService(this, accountManager, titulService.admins(), reportsConfig, discordModeration);
        botManager = new BotManager(this, authConfig, loginConfirmationManager, telegramBotMessages, discordBotMessages,
                rolesConfig, bindingService, passwordService, twinkService, mainConfig, skinService, skinsConfig,
                skinsBotMessages, new BankService(this, mainConfig), titulService, reportService);
        hookFlectoneModeration(discordModeration);
        titulService.start();

        if (authConfig.bots.loginConfirmation.enabled) {
            getLogger().info("Подтверждение входа через ботов активировано (интервал: "
                    + authConfig.bots.loginConfirmation.intervalHours + " ч., таймаут: "
                    + authConfig.bots.loginConfirmation.timeoutSeconds + " сек.)");
        }
    }

    private void hookFlectoneModeration(DiscordModeration discordModeration) {
        hookFlectoneModeration(discordModeration, 0);
    }

    private void hookFlectoneModeration(DiscordModeration discordModeration, int attempt) {
        getServer().getScheduler().runTask(this, () -> {
            try {
                if (getServer().getPluginManager().isPluginEnabled("FlectonePulse")) {
                    flectoneModerationListener = FlectoneModerationListener.register(discordModeration,
                            getLogger(), accountManager, accountRepository,
                            () -> mainConfig.module.flectonepulse.enabled, () -> fpConfig, () -> fpMessages,
                            botManager::sendBanNotice);
                    if (flectoneModerationListener == null) {
                        if (attempt < 15) {
                            getServer().getScheduler().runTaskLater(this, () -> hookFlectoneModeration(discordModeration, attempt + 1), 40L);
                            return;
                        }
                        getLogger().warning("FlectonePulse API не стал готов после 15 попыток — синхронизация наказаний отключена.");
                    }
                }
                if (flectoneModerationListener == null && mainConfig.module.flectonepulse.enabled) {
                    getLogger().warning("FlectonePulse отсутствует или его API не готов к регистрации наказаний.");
                }
            } catch (LinkageError | RuntimeException error) {
                getLogger().log(Level.WARNING, "Не удалось подключить события FlectonePulse для синхронизации наказаний", error);
            }
        });
    }

    public String botBan(BindingType type, String id) {
        var listener = flectoneModerationListener;
        return listener == null ? null : listener.blockedMessage(type, id);
    }

    public boolean personalBanEmbed() {
        return fpMessages.personalBan.embed;
    }

    public void reportedBan(UUID player, int banId, String moderator) {
        var listener = flectoneModerationListener;
        if (listener == null) return;
        Runnable task = () -> {
            try {
                listener.reportedBan(player, banId, moderator);
            } catch (RuntimeException error) {
                getLogger().log(Level.WARNING, "Ошибка синхронизации выданного по жалобе бана " + banId, error);
            }
        };
        if (org.bukkit.Bukkit.isPrimaryThread()) {
            getServer().getScheduler().runTaskAsynchronously(this, task);
        } else {
            task.run();
        }
    }

    private void startBots() {
        botManager.checkBotConfiguration();
        botManager.startBots();

        velocityBridge = new VelocityBridge(this, mainConfig, authConfig, accountManager, loginConfirmationManager, twinkService);
        velocityBridge.start();
    }

    public AccountRepository accountRepository() {
        return accountRepository;
    }

    public BindingService bindingService() {
        return bindingService;
    }

    public synchronized void onConfigReloaded() {
        if (velocityBridge != null) {
            velocityBridge.reload();
        }
        syncLoginListener();
        if (luckPermsRoleListener != null) {
            luckPermsRoleListener.register();
        }
    }

    private void syncLoginListener() {
        boolean shouldRunStandalone = mainConfig.module.auth.enabled && !mainConfig.isVelocityMode();
        if (shouldRunStandalone && loginConfirmationListener == null) {
            loginConfirmationListener = new LoginConfirmationListener(loginConfirmationManager);
            getServer().getPluginManager().registerEvents(loginConfirmationListener, this);
        } else if (!shouldRunStandalone && loginConfirmationListener != null) {
            org.bukkit.event.HandlerList.unregisterAll(loginConfirmationListener);
            loginConfirmationListener = null;
        }
    }

    private void registerCommands() {
        RegisteredPlayerNames registeredPlayerNames = new RegisteredPlayerNames(this, accountManager);
        registeredPlayerNames.refreshAsync();

        Lamp<BukkitCommandActor> lamp = BukkitLamp.builder(this)
                .exceptionHandler(new CommandExceptionHandler(authMessagesConfig))
                .suggestionProviders(providers ->
                        providers.addProvider(OfflinePlayer.class, context -> registeredPlayerNames.get()))
                .build();

        activeRoleService = new ActiveRoleService(accountManager, botManager::getDiscordBot, rolesConfig);

        lamp.register(
                new z.caAuth.commands.DatabaseCommands(this, accountRepository, authMessagesConfig),
                new BindingCommand(this, accountManager, authMessagesConfig, mainConfig),
                new UnbindCommand(this, accountManager, bindingService, authMessagesConfig),
                new ActivityPlayerCommand(this, activeRoleService, authMessagesConfig),
                new SkinsCommand(skinsGui, skinService, skinsConfig, authMessagesConfig),
                new CaAuthCommand(this, authConfig, authMessagesConfig, discordBotMessages,
                        telegramBotMessages, rolesConfig, accountManager, mainConfig, botManager,
                        new BindingLookup(accountManager, botManager), skinsConfig, skinsBotMessages, reportService, reportsConfig, this::reloadFlectone));
    }

    private void registerListeners() {
        syncLoginListener();
        getServer().getPluginManager().registerEvents(new LoginConfirmationFreezeListener(loginConfirmationManager, authMessagesConfig), this);
        getServer().getPluginManager().registerEvents(skinsGui, this);

        luckPermsRoleListener = new LuckPermsRoleListener(this, botManager::getDiscordBot, rolesConfig);
        luckPermsRoleListener.register();
    }

    private void hookPlanNextTick() {
        getServer().getScheduler().runTask(this, () -> {
            if (!getServer().getPluginManager().isPluginEnabled("Plan")) {
                getLogger().warning("Plan API не найден — роли по времени игры работать не будут.");
                return;
            }
            PlanHook planHook = new PlanHook(rolesConfig);
            PlaytimeProvider playtimeProvider = planHook.hookIntoPlan().orElse(null);
            if (playtimeProvider != null) {
                attachPlan(playtimeProvider);
                return;
            }
            getLogger().info("Plan API ещё не готов, ожидаем событие инициализации Plan...");
            planHook.registerEnableListener(provider ->
                    getServer().getScheduler().runTask(this, () -> attachPlan(provider)));
        });
    }

    private void attachPlan(PlaytimeProvider playtimeProvider) {
        if (!planHooked.compareAndSet(false, true)) {
            return;
        }
        if (activeRoleService != null) {
            activeRoleService.setPlaytimeProvider(playtimeProvider);
        }
        getServer().getPluginManager().registerEvents(
                new ActiveRoleSyncScheduler(this, accountManager, botManager::getDiscordBot, rolesConfig, playtimeProvider),
                this);
        getLogger().info("Plan API подключён — роли по времени игры активны.");
    }
}
