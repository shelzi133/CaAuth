package z.caAuth.bots.discord;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.entities.Activity;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.channel.concrete.PrivateChannel;
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.components.buttons.Button;
import net.dv8tion.jda.api.utils.messages.MessageCreateData;
import net.dv8tion.jda.api.utils.FileUpload;
import okhttp3.OkHttpClient;
import org.bukkit.Bukkit;
import z.caAuth.CaAuth;
import org.bukkit.scheduler.BukkitTask;
import z.caAuth.account.BindingType;
import z.caAuth.banking.BankService;
import z.caAuth.privates.PrivateBotMenu;
import net.dv8tion.jda.api.interactions.callbacks.IReplyCallback;
import net.dv8tion.jda.api.interactions.components.ActionRow;
import net.dv8tion.jda.api.interactions.components.text.TextInput;
import net.dv8tion.jda.api.interactions.components.text.TextInputStyle;
import net.dv8tion.jda.api.interactions.modals.Modal;
import z.caAuth.binding.BindingService;
import z.caAuth.binding.PasswordService;
import z.caAuth.binding.TwinkService;
import z.caAuth.bots.BotProxy;
import z.caAuth.bots.ChatBot;
import z.caAuth.bots.discord.role.DiscordRoleService;
import z.caAuth.config.AuthConfig;
import z.caAuth.config.DiscordBotMessages;
import z.caAuth.config.DiscordBotMessages.ButtonKey;
import z.caAuth.config.DiscordBotMessages.EmbedType;
import z.caAuth.config.RolesConfig;
import z.caAuth.config.SkinsBotMessages;
import z.caAuth.config.SkinsConfig;
import z.caAuth.integration.placeholderapi.OnlineCounter;
import z.caAuth.login.LoginConfirmationManager;
import z.caAuth.skins.SkinService;
import z.caAuth.titul.TitulRequest;
import z.caAuth.titul.TitulService;
import z.caAuth.reports.ReportService;
import z.caAuth.reports.ReportTransport;

import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

public class DiscordBot extends ListenerAdapter implements ChatBot {

    private static final String LOGIN_CONFIRM_PREFIX = "login_confirm_";
    private static final String LOGIN_DENY_PREFIX = "login_deny_";
    private static final long PRESENCE_UPDATE_PERIOD_TICKS = 200L;

    private final CaAuth plugin;
    private final LoginConfirmationManager confirmationManager;
    private final DiscordMessageHandler messageHandler;
    private final DiscordMenu menu;
    private final DiscordEmbeds embeds;
    private final DiscordRoleService roleService;
    private final DiscordBotMessages messages;
    private final OnlineCounter onlineCounter;
    private final String token;
    private final String guildId;
    private final AuthConfig authConfig;
    private final AuthConfig.Proxy proxy;
    private final DiscordSkinsMenu skinsMenu;
    private final DiscordTitulMenu titulMenu;
    private final TitulService titulService;
    private final PrivateBotMenu privateMenu;
    private final boolean captureDiscordEvidence;
    private final BindingService bindingService;
    private volatile ReportService reports;
    private volatile DiscordReports reportTransport;

    private volatile java.util.concurrent.ExecutorService eventPool;
    private volatile JDA jda;
    private volatile boolean isRunning = false;
    private volatile BukkitTask presenceUpdateTask;
    private volatile int lastPresenceCount = -1;

    public DiscordBot(CaAuth plugin, BindingService bindingService, PasswordService passwordService,
                      TwinkService twinkService, DiscordBotMessages messagesConfig, RolesConfig rolesConfig, LoginConfirmationManager confirmationManager,
                      String token, String guildId, AuthConfig authConfig, SkinService skinService, SkinsConfig skinsConfig,
                      SkinsBotMessages skinsBot, BankService bankService, TitulService titulService,
                      PrivateBotMenu privateMenu, boolean captureDiscordEvidence) {
        this.plugin = plugin;
        this.bindingService = bindingService;
        this.titulService = titulService;
        this.privateMenu = privateMenu;
        this.captureDiscordEvidence = captureDiscordEvidence;
        this.confirmationManager = confirmationManager;
        this.messages = messagesConfig;
        this.onlineCounter = new OnlineCounter(plugin);
        this.token = token;
        this.guildId = guildId;
        this.authConfig = authConfig;
        this.proxy = BotProxy.appliesTo(authConfig.proxy, BindingType.DISCORD) ? authConfig.proxy : null;
        this.roleService = new DiscordRoleService(plugin, bindingService, rolesConfig, this);
        this.embeds = new DiscordEmbeds(messagesConfig);
        this.skinsMenu = new DiscordSkinsMenu(bindingService, skinService, skinsConfig, skinsBot, embeds);
        this.titulMenu = new DiscordTitulMenu(titulService, skinsBot, messagesConfig, embeds);
        this.menu = new DiscordMenu(bindingService, passwordService, twinkService, messagesConfig, embeds, skinsMenu, skinsBot, roleService, bankService, titulMenu, privateMenu);
        this.messageHandler = new DiscordMessageHandler(bindingService, messagesConfig, roleService, embeds, menu, passwordService::isAvailable);
    }

    @Override
    public BindingType type() {
        return BindingType.DISCORD;
    }

    @Override
    public void start() {
        if (token == null || token.isEmpty()) {
            plugin.getLogger().warning("Discord токен не настроен!");
            return;
        }

        try {
            eventPool=java.util.concurrent.Executors.newFixedThreadPool(4,task -> {
                Thread thread=new Thread(task,"CaAuth-Discord-events");
                thread.setDaemon(true);
                return thread;
            });
            JDABuilder builder = JDABuilder.createDefault(token)
                    .setEventPool(eventPool,true)
                    .addEventListeners(this);
            if(captureDiscordEvidence) builder.enableIntents(net.dv8tion.jda.api.requests.GatewayIntent.MESSAGE_CONTENT);
            if (proxy != null) {
                BotProxy.installAuthenticator(proxy);
                builder.setHttpClientBuilder(BotProxy.applyTo(new OkHttpClient.Builder(), proxy));
                builder.setWebsocketFactory(BotProxy.webSocketFactory(proxy));
                plugin.getLogger().info("Discord бот запускается через прокси "
                        + proxy.host + ":" + proxy.port + " (" + proxy.type + ")");
            }
            jda = builder.build();
            jda.awaitReady();
            registerCommands();

            isRunning = true;
            bindingService.setDiscordUnbindHandler(roleService::revokeBinding);
            startPresenceUpdater();
            plugin.getLogger().info("Discord бот успешно запущен!");
        } catch (Exception e) {
            String errorMsg = e.getMessage();
            if (errorMsg != null && (errorMsg.contains("4004") || errorMsg.contains("AUTHENTICATION_FAILED"))) {
                plugin.getLogger().severe("Ошибка аутентификации Discord бота: токен неверный или истек. Проверьте bots.discord.token в config.yml");
            } else {
                plugin.getLogger().severe("Ошибка при запуске Discord бота: " + errorMsg);
                e.printStackTrace();
            }
            isRunning = false;
            if (jda != null) {
                try { jda.shutdownNow(); } catch (Exception ignored) {}
                jda = null;
            }
            if (eventPool != null) {
                eventPool.shutdownNow();
                eventPool = null;
            }
        }
    }

    @Override
    public void stop() {
        stopPresenceUpdater();
        isRunning = false;
        bindingService.setDiscordUnbindHandler(null);
        JDA currentJda = jda;
        if (currentJda != null) {
            currentJda.shutdown();
            try {
                if (!currentJda.awaitShutdown(Duration.ofSeconds(5))) {
                    currentJda.shutdownNow();
                    currentJda.awaitShutdown(Duration.ofSeconds(5));
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                currentJda.shutdownNow();
            }
            jda = null;
            plugin.getLogger().info("Discord бот остановлен.");
        }
        var pool = eventPool;
        if (pool != null) {
            pool.shutdownNow();
            eventPool = null;
        }
    }

    private void registerCommands() {
        jda.updateCommands()
                .addCommands(Commands.slash(DiscordMenu.COMMAND_NAME, messages.getMenuCommandDescription()))
                .queue(success -> {}, failure -> plugin.getLogger().warning(
                        "Не удалось зарегистрировать команды Discord бота: " + failure.getMessage()));
    }

    private void startPresenceUpdater() {
        stopPresenceUpdater();
        lastPresenceCount = -1;
        presenceUpdateTask = Bukkit.getScheduler().runTaskTimer(plugin,
                () -> updatePresence(false), 5L, PRESENCE_UPDATE_PERIOD_TICKS);
    }

    public int updatePresence(boolean force) {
        if (jda == null || !isRunning || jda.getStatus() != JDA.Status.CONNECTED) return -1;
        try {
            int online = onlineCounter.count() * authConfig.bots.discord.fakeOnline;
            if (force || online != lastPresenceCount) {
                lastPresenceCount = online;
                jda.getPresence().setActivity(Activity.watching(messages.getPresence(online)));
            }
            return online;
        } catch (Exception e) {
            plugin.getLogger().warning("Discord presence update: " + e.getMessage());
            return -1;
        }
    }

    private void stopPresenceUpdater() {
        if (presenceUpdateTask != null) {
            presenceUpdateTask.cancel();
            presenceUpdateTask = null;
        }
    }

    @Override
    public boolean isRunning() {
        return isRunning && jda != null && jda.getStatus() == JDA.Status.CONNECTED;
    }

    public JDA getJda() {
        return jda;
    }

    public void attachReports(ReportService service) {
        reports = service;
        reportTransport = new DiscordReports(jda, service);
        service.register(BindingType.DISCORD, reportTransport);
        menu.setReports(service);
    }

    public void detachReports() {
        ReportService service = reports;
        DiscordReports transport = reportTransport;
        reports = null;
        reportTransport = null;
        menu.setReports(null);
        if (service != null && transport != null) service.unregister(BindingType.DISCORD, transport);
    }

    public void publishReports() {
        ReportService service = reports;
        DiscordReports transport = reportTransport;
        if (transport == null || service == null || !service.config().enabled) throw new IllegalStateException("Reports unavailable");
        transport.publish();
    }

    public String getGuildId() {
        return guildId;
    }

    @Override
    public String resolveDisplay(String discordUserId) {
        if (!isRunning() || discordUserId == null || discordUserId.isBlank()) return null;
        try {
            long snowflake = Long.parseLong(discordUserId.trim());
            User u = jda.retrieveUserById(snowflake).complete();
            String username = u.getName();
            String global = u.getGlobalName();
            return (global != null && !global.isBlank()) ? global + " (@" + username + ")" : "@" + username;
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public boolean sendLoginConfirmation(String discordId, String playerName, String token, int timeoutSeconds) {
        if (jda == null || !isRunning() || discordId == null || discordId.isBlank()) return false;
        try {
            long snowflake = Long.parseLong(discordId.trim());
            jda.retrieveUserById(snowflake).queue(user -> {
                user.openPrivateChannel().queue(channel -> {
                    Button confirmBtn = embeds.button(ButtonKey.LOGIN_CONFIRM, LOGIN_CONFIRM_PREFIX + token,
                            messages.getLoginConfirmButton());
                    Button denyBtn = embeds.button(ButtonKey.LOGIN_DENY, LOGIN_DENY_PREFIX + token,
                            messages.getLoginDenyButton());

                    channel.sendMessageEmbeds(embeds.embed(EmbedType.WARNING, messages.getLoginConfirmTitle(),
                                    messages.getLoginConfirmDescription(playerName, timeoutSeconds)))
                            .addActionRow(confirmBtn, denyBtn)
                            .queue(success -> {}, failure -> plugin.getLogger().warning(
                                    "Не удалось отправить запрос подтверждения входа в Discord: " + failure.getMessage()));
                }, failure -> plugin.getLogger().warning(
                        "Не удалось открыть личные сообщения Discord для подтверждения входа: " + failure.getMessage()));
            }, failure -> plugin.getLogger().warning(
                    "Не удалось найти Discord пользователя для подтверждения входа: " + failure.getMessage()));
            return true;
        } catch (NumberFormatException e) {
            plugin.getLogger().warning("Некорректный Discord ID для подтверждения входа: " + discordId);
            return false;
        } catch (Exception e) {
            plugin.getLogger().warning("Ошибка при отправке запроса подтверждения входа в Discord: " + e.getMessage());
            return false;
        }
    }

    public boolean requestSkinPng(String discordId, UUID account, int slot) {
        if (!isRunning() || discordId == null || discordId.isBlank()) return false;
        String userId = discordId.trim();
        try {
            long snowflake = Long.parseLong(userId);
            jda.retrieveUserById(snowflake).queue(user -> user.openPrivateChannel().queue(
                    channel -> skinsMenu.sendPngRequest(channel, userId, account, slot),
                    failure -> plugin.getLogger().warning(
                            "Не удалось открыть личные сообщения Discord для скина: " + failure.getMessage())),
                    failure -> plugin.getLogger().warning(
                            "Не удалось найти Discord пользователя для скина: " + failure.getMessage()));
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    @Override
    public void sendNotice(String discordId, String text) {
        withPrivateChannel(discordId, channel -> channel.sendMessageEmbeds(embeds.embed(EmbedType.INFO, text))
                .queue(success -> {}, failure -> plugin.getLogger().warning(
                        "Не удалось отправить сообщение в Discord: " + failure.getMessage())));
    }

    @Override
    public void sendBanNotice(String discordId, String text) {
        withPrivateChannel(discordId, channel -> channel.sendMessage(personalBanMessage(text))
                .queue(null, failure -> plugin.getLogger().warning("Не удалось отправить бан в Discord: " + failure.getMessage())));
    }

    @Override
    public void sendTitulRequest(String discordId, TitulRequest request) {
        withPrivateChannel(discordId, channel -> {
            MessageCreateData data = titulMenu.notification(request);
            if (data != null) {
                channel.sendMessage(data).queue(success -> {}, failure -> plugin.getLogger().warning(
                        "Не удалось отправить заявку на титул в Discord: " + failure.getMessage()));
            }
        });
    }

    private void withPrivateChannel(String discordId, Consumer<PrivateChannel> action) {
        if (!isRunning() || discordId == null || discordId.isBlank()) return;
        try {
            long snowflake = Long.parseLong(discordId.trim());
            jda.retrieveUserById(snowflake).queue(user -> user.openPrivateChannel().queue(action,
                            failure -> plugin.getLogger().warning(
                                    "Не удалось открыть личные сообщения Discord: " + failure.getMessage())),
                    failure -> plugin.getLogger().warning(
                            "Не удалось найти Discord пользователя: " + failure.getMessage()));
        } catch (NumberFormatException e) {
            plugin.getLogger().warning("Некорректный Discord ID: " + discordId);
        }
    }

    public DiscordRoleService getRoleService() {
        return roleService;
    }

    @Override
    public void onButtonInteraction(ButtonInteractionEvent event) {
        if (replyIfBanned(event)) return;
        String componentId = event.getComponentId();
        if (privateMenu != null && PrivateBotMenu.handles(componentId)) {
            if (componentId.equals(PrivateBotMenu.HOME)) {
                menu.replyMenu(event);
            } else {
                String prompt = privateMenu.prompt(componentId);
                if (prompt != null) {
                    TextInput input = TextInput.create("value", prompt, TextInputStyle.SHORT).setMaxLength(100).build();
                    event.replyModal(Modal.create(componentId, privateMenu.modalTitle()).addActionRow(input).build()).queue();
                } else {
                    showPrivates(event, componentId, null);
                }
            }
            return;
        }
        if(componentId.equals("rp:menu")) { menu.replyMenu(event,()->learnAdmin(event.getUser())); return; }
        ReportService currentReports = reports;
        if(componentId.startsWith("rp:custom:") && currentReports != null) {
            var input=net.dv8tion.jda.api.interactions.components.text.TextInput.create("duration",currentReports.text("durationLabel"),net.dv8tion.jda.api.interactions.components.text.TextInputStyle.SHORT).setMaxLength(10).build();
            event.replyModal(net.dv8tion.jda.api.interactions.modals.Modal.create("report_duration:"+componentId.substring("rp:custom:".length()),currentReports.text("durationModal")).addActionRow(input).build()).queue();
            return;
        }
        if(componentId.startsWith("rp:reason-entry:") && currentReports != null) {
            String context=componentId.substring("rp:reason-entry:".length());
            var input=net.dv8tion.jda.api.interactions.components.text.TextInput.create("reason",currentReports.text("reasonLabel"),net.dv8tion.jda.api.interactions.components.text.TextInputStyle.PARAGRAPH).setMaxLength(currentReports.config().maxReasonLength).build();
            event.replyModal(net.dv8tion.jda.api.interactions.modals.Modal.create("report_reason:"+context,currentReports.text("reasonModal")).addActionRow(input).build()).queue();
            return;
        }
        if (componentId.equals("rp:new") && currentReports != null && currentReports.config().enabled) {
            if(event.getGuild()==null || !event.getChannel().getId().equals(currentReports.config().discordChannelId)) {
                event.reply(currentReports.text("discordChannelOnly")).setEphemeral(true).queue(); return;
            }
            var nick = net.dv8tion.jda.api.interactions.components.text.TextInput.create("offender", currentReports.text("modalOffender"), net.dv8tion.jda.api.interactions.components.text.TextInputStyle.SHORT).setMinLength(3).setMaxLength(16).build();
            var description = net.dv8tion.jda.api.interactions.components.text.TextInput.create("description", currentReports.text("modalDescription"), net.dv8tion.jda.api.interactions.components.text.TextInputStyle.PARAGRAPH).setMaxLength(currentReports.config().maxDescriptionLength).build();
            var incidentTime=net.dv8tion.jda.api.interactions.components.text.TextInput.create("incidentTime",currentReports.text("modalIncidentTime"),net.dv8tion.jda.api.interactions.components.text.TextInputStyle.SHORT).setPlaceholder(currentReports.text("modalIncidentTimePlaceholder")).setMinLength(1).setMaxLength(100).setRequired(true).build();
            event.replyModal(net.dv8tion.jda.api.interactions.modals.Modal.create("report_form", currentReports.text("modalTitle")).addActionRow(nick).addActionRow(description).addActionRow(incidentTime).build()).queue();
            return;
        }
        if (componentId.startsWith(ReportService.PREFIX) && currentReports != null) {
            var member = event.getMember();
            String moderatorName = member == null ? event.getUser().getEffectiveName() : member.getEffectiveName();
            acknowledgeReport(event,hook -> {
                currentReports.action(BindingType.DISCORD, event.getUser().getId(), moderatorName, componentId, view -> {
                    replyReportPrivately(currentReports, hook, event.getUser().getId(), view);
                });
            });
            return;
        }
        learnAdmin(event.getUser());
        if (titulMenu.isTitulCallback(componentId)) {
            titulMenu.handleButton(event);
        } else if (menu.isMenuCallback(componentId)) {
            menu.handleButton(event);
        } else if (skinsMenu.isSkinsCallback(componentId)) {
            skinsMenu.handleButton(event);
        } else if (componentId.startsWith(LOGIN_CONFIRM_PREFIX)) {
            String loginToken = componentId.substring(LOGIN_CONFIRM_PREFIX.length());
            confirmationManager.confirm(loginToken);
            event.editMessageEmbeds(embeds.embed(EmbedType.SUCCESS, messages.getLoginConfirmed()))
                    .setComponents(Collections.emptyList()).queue();
        } else if (componentId.startsWith(LOGIN_DENY_PREFIX)) {
            String loginToken = componentId.substring(LOGIN_DENY_PREFIX.length());
            confirmationManager.deny(loginToken);
            event.editMessageEmbeds(embeds.embed(EmbedType.ERROR, messages.getLoginDenied()))
                    .setComponents(Collections.emptyList()).queue();
        }
    }

    @Override
    public void onModalInteraction(ModalInteractionEvent event) {
        if (replyIfBanned(event)) return;
        if (privateMenu != null && PrivateBotMenu.handles(event.getModalId())) {
            var input = event.getValue("value");
            showPrivates(event, event.getModalId(), input == null ? "" : input.getAsString());
            return;
        }
        ReportService currentReports = reports;
        if(event.getModalId().startsWith("report_duration:") && currentReports != null) {
            String context=event.getModalId().substring("report_duration:".length());
            String[] values=context.split(":");
            acknowledgeReport(event,hook -> currentReports.customDuration(BindingType.DISCORD,event.getUser().getId(),Long.parseLong(values[0]),values[1],event.getValue("duration").getAsString().trim(),view -> hook.sendMessageEmbeds(DiscordReports.embed(view,currentReports.config())).setEphemeral(true).setComponents(DiscordReports.rows(view,currentReports.config())).queue()));
            return;
        }

        if(event.getModalId().startsWith("report_reason:") && currentReports != null) {
            String[] context=event.getModalId().split(":");
            acknowledgeReport(event,hook -> currentReports.submitReason(BindingType.DISCORD,event.getUser().getId(),Long.parseLong(context[1]),context[2],Long.parseLong(context[3]),event.getValue("reason").getAsString(),view -> hook.sendMessageEmbeds(DiscordReports.embed(view,currentReports.config())).setEphemeral(true).setComponents(DiscordReports.rows(view,currentReports.config())).queue()));
            return;
        }

        if (event.getModalId().equals("report_form") && currentReports != null) {
            acknowledgeReport(event,hook -> currentReports.discordForm(event.getUser().getId(), event.getGuild()==null?"":event.getChannel().getId(), event.getValue("offender").getAsString().trim(), event.getValue("description").getAsString().trim(), event.getValue("incidentTime")==null?"":event.getValue("incidentTime").getAsString().trim(), view -> replyReportPrivately(currentReports, hook, event.getUser().getId(), view)));
            return;
        }
        if (menu.isMenuModal(event.getModalId())) {
            menu.handleModal(event);
        } else if (skinsMenu.isSkinsModal(event.getModalId())) {
            skinsMenu.handleModal(event);
        }
    }

    private void showPrivates(IReplyCallback event, String id, String input) {
        event.deferReply(true).queue(hook -> {
            java.util.function.Consumer<PrivateBotMenu.Screen> reply = screen -> {
                List<ActionRow> rows = screen.rows().stream()
                        .map(row -> ActionRow.of(row.stream()
                                .map(button -> embeds.button(button.discordStyle(), button.id(), button.text()))
                                .toList()))
                        .toList();
                hook.editOriginalEmbeds(embeds.embed(screen.type(), screen.title(), screen.text(),
                                privateMenu.embedColor(screen.type())))
                        .setAllowedMentions(List.of()).setComponents(rows).queue();
            };
            String sender = event.getUser().getId();
            if (input == null) {
                privateMenu.open(BindingType.DISCORD, sender, id, reply);
            } else {
                privateMenu.submit(BindingType.DISCORD, sender, id, input, reply);
            }
        });
    }

    @Override
    public void onSlashCommandInteraction(SlashCommandInteractionEvent event) {
        if (event.getName().equals(DiscordMenu.COMMAND_NAME)) {
            if (replyIfBanned(event)) return;
            menu.replyMenu(event, () -> learnAdmin(event.getUser()));
        }
    }

    @Override
    public void onMessageReceived(MessageReceivedEvent event) {
        if (event.getAuthor().isBot()) return;
        ReportService currentReports = reports;
        if(event.isFromGuild()) {
            if(captureDiscordEvidence && currentReports!=null && currentReports.config().enabled && !event.getMessage().getAttachments().isEmpty()) {
                int maxBytes = Math.max(1, currentReports.config().maxAttachmentBytes);
                List<ReportService.Upload> uploads=event.getMessage().getAttachments().stream().map(file -> new ReportService.Upload(file.getFileName(),file.getSize(),()->
                        downloadAttachmentBounded(file, maxBytes))).toList();
                currentReports.ticketEvidence(event.getChannel().getId(),event.getAuthor().getId(),uploads,
                        ban -> sendBanNotice(event.getAuthor().getId(), ban),
                        view -> event.getAuthor().openPrivateChannel().queue(channel -> channel.sendMessageEmbeds(DiscordReports.embed(view,currentReports.config())).setAllowedMentions(List.of()).queue()));
            }
            return;
        }
        String userId = event.getAuthor().getId();
        String ban = plugin.botBan(type(), userId);
        if (ban != null) {
            event.getChannel().sendMessage(personalBanMessage(ban)).queue();
            return;
        }
        learnAdmin(event.getAuthor());
        String text = event.getMessage().getContentRaw();
        if (menu.isMenuText(text.trim())) {
            menu.sendMenu(event.getChannel(), userId);
            return;
        }
        if (!event.getMessage().getAttachments().isEmpty() && skinsMenu.hasPendingPng(userId)) {
            skinsMenu.handlePrivateMessage(event);
            return;
        }
        if (currentReports != null && currentReports.config().enabled) {
            int maxBytes = Math.max(1, currentReports.config().maxAttachmentBytes);
            List<ReportService.Upload> uploads = event.getMessage().getAttachments().stream()
                    .map(a -> new ReportService.Upload(a.getFileName(), a.getSize(), () ->
                            downloadAttachmentBounded(a, maxBytes))).toList();
            currentReports.message(BindingType.DISCORD, userId, text, uploads,
                    view -> {
                        var reply = event.getChannel().sendMessageEmbeds(DiscordReports.embed(view,currentReports.config())).setAllowedMentions(List.of()).setComponents(DiscordReports.rows(view,currentReports.config()));
                        reply.queue(sent -> {
                            for (var evidence : view.evidence())
                                event.getChannel().sendFiles(FileUpload.fromData(evidence.bytes(), evidence.name())).queue();
                        });
                    },
                    () -> handlePrivateInput(event));
            return;
        }
        handlePrivateInput(event);
    }

    private static byte[] downloadAttachmentBounded(net.dv8tion.jda.api.entities.Message.Attachment file, int maxBytes) throws Exception {
        try (var stream = file.getProxy().download().get(30, java.util.concurrent.TimeUnit.SECONDS)) {
            byte[] data = stream.readNBytes(maxBytes + 1);
            if (data.length > maxBytes) {
                throw new java.io.IOException("Attachment exceeds max size: " + maxBytes);
            }
            return data;
        }
    }

    private void handlePrivateInput(MessageReceivedEvent event) {
        if (skinsMenu.hasPendingPng(event.getAuthor().getId())) {
            skinsMenu.handlePrivateMessage(event);
            return;
        }
        messageHandler.handlePrivateMessage(event);
    }

    private boolean replyIfBanned(IReplyCallback event) {
        String ban = plugin.botBan(type(), event.getUser().getId());
        if (ban == null) return false;
        event.reply(personalBanMessage(ban)).setEphemeral(true).queue();
        return true;
    }

    private MessageCreateData personalBanMessage(String text) {
        var message = new net.dv8tion.jda.api.utils.messages.MessageCreateBuilder().setAllowedMentions(List.of());
        if (plugin.personalBanEmbed()) {
            message.setEmbeds(new net.dv8tion.jda.api.EmbedBuilder().setDescription(text).setColor(0xED4245).build());
        } else {
            message.setContent(text);
        }
        return message.build();
    }

    private void acknowledgeReport(net.dv8tion.jda.api.interactions.callbacks.IReplyCallback event,java.util.function.Consumer<net.dv8tion.jda.api.interactions.InteractionHook> action) {
        long started=System.nanoTime();
        long age=System.currentTimeMillis()-event.getTimeCreated().toInstant().toEpochMilli();
        event.deferReply(true).queue(hook -> {
            learnAdmin(event.getUser());
            action.accept(hook);
        },failure -> {
            long requestMillis=java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started);
            String code=failure instanceof net.dv8tion.jda.api.exceptions.ErrorResponseException response?String.valueOf(response.getErrorCode()):failure.getClass().getSimpleName();
            plugin.getLogger().warning("Discord acknowledgement failed: event="+event.getId()+", age="+age+"ms, request="+requestMillis+"ms, error="+code+". Check network/proxy and whether another instance uses this bot token.");
        });
    }

    private void replyReportPrivately(ReportService currentReports, net.dv8tion.jda.api.interactions.InteractionHook hook,String user,z.caAuth.reports.ReportTransport.View view) {
        hook.editOriginalEmbeds(DiscordReports.embed(view,currentReports.config())).setAllowedMentions(List.of()).setComponents(DiscordReports.rows(view,currentReports.config())).queue(sent -> {
            for(var evidence:view.evidence()) hook.sendFiles(FileUpload.fromData(evidence.bytes(),evidence.name())).setEphemeral(true).queue();
        },failure -> {
            plugin.getLogger().warning("Discord private report reply failed: "+failure.getClass().getSimpleName());
        });
    }

    private void learnAdmin(User user) {
        titulService.admins().learn(BindingType.DISCORD, user.getId(), user.getName());
    }
}
