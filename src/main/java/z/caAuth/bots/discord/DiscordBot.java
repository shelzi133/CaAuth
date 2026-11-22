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
import org.bukkit.plugin.java.JavaPlugin;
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

    private final JavaPlugin plugin;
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
    private volatile ReportService reports;
    private DiscordReports reportTransport;

    private java.util.concurrent.ExecutorService eventPool;
    private JDA jda;
    private boolean isRunning = false;
    private BukkitTask presenceUpdateTask;
    private int lastPresenceCount = -1;

    public DiscordBot(JavaPlugin plugin, BindingService bindingService, PasswordService passwordService,
                      TwinkService twinkService, DiscordBotMessages messagesConfig, RolesConfig rolesConfig, LoginConfirmationManager confirmationManager,
                      String token, String guildId, AuthConfig authConfig, SkinService skinService, SkinsConfig skinsConfig,
                      SkinsBotMessages skinsBot, BankService bankService, TitulService titulService,
                      PrivateBotMenu privateMenu, boolean captureDiscordEvidence) {
        this.plugin = plugin;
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
        bindingService.setDiscordUnbindHandler(roleService::revokeBinding);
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
            if(eventPool!=null) eventPool.shutdownNow();
        }
    }

    @Override
    public void stop() {
        stopPresenceUpdater();
        if (jda != null) {
            isRunning = false;
            jda.shutdown();
            try {
                if (!jda.awaitShutdown(Duration.ofSeconds(5))) {
                    jda.shutdownNow();
                    jda.awaitShutdown(Duration.ofSeconds(5));
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                jda.shutdownNow();
            }
            plugin.getLogger().info("Discord бот остановлен.");
        }
        if(eventPool!=null) eventPool.shutdownNow();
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
        if (service != null && reportTransport != null) service.unregister(BindingType.DISCORD, reportTransport);
        reports = null;
    }

    public void publishReports() {
        if (reportTransport == null || reports == null || !reports.config().enabled) throw new IllegalStateException("Reports unavailable");
        reportTransport.publish();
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
        if(componentId.startsWith("rp:custom:") && reports != null) {
            var input=net.dv8tion.jda.api.interactions.components.text.TextInput.create("duration",reports.text("durationLabel"),net.dv8tion.jda.api.interactions.components.text.TextInputStyle.SHORT).setMaxLength(10).build();
            event.replyModal(net.dv8tion.jda.api.interactions.modals.Modal.create("report_duration:"+componentId.substring("rp:custom:".length()),reports.text("durationModal")).addActionRow(input).build()).queue();
            return;
        }
        if(componentId.startsWith("rp:reason-entry:") && reports != null) {
            String context=componentId.substring("rp:reason-entry:".length());
            var input=net.dv8tion.jda.api.interactions.components.text.TextInput.create("reason",reports.text("reasonLabel"),net.dv8tion.jda.api.interactions.components.text.TextInputStyle.PARAGRAPH).setMaxLength(reports.config().maxReasonLength).build();
            event.replyModal(net.dv8tion.jda.api.interactions.modals.Modal.create("report_reason:"+context,reports.text("reasonModal")).addActionRow(input).build()).queue();
            return;
        }
        if (componentId.equals("rp:new") && reports != null && reports.config().enabled) {
            if(event.getGuild()==null || !event.getChannel().getId().equals(reports.config().discordChannelId)) {
                event.reply(reports.text("discordChannelOnly")).setEphemeral(true).queue(); return;
            }
            var nick = net.dv8tion.jda.api.interactions.components.text.TextInput.create("offender", reports.text("modalOffender"), net.dv8tion.jda.api.interactions.components.text.TextInputStyle.SHORT).setMinLength(3).setMaxLength(16).build();
            var description = net.dv8tion.jda.api.interactions.components.text.TextInput.create("description", reports.text("modalDescription"), net.dv8tion.jda.api.interactions.components.text.TextInputStyle.PARAGRAPH).setMaxLength(reports.config().maxDescriptionLength).build();
            var incidentTime=net.dv8tion.jda.api.interactions.components.text.TextInput.create("incidentTime",reports.text("modalIncidentTime"),net.dv8tion.jda.api.interactions.components.text.TextInputStyle.SHORT).setPlaceholder(reports.text("modalIncidentTimePlaceholder")).setMinLength(1).setMaxLength(100).setRequired(true).build();
            event.replyModal(net.dv8tion.jda.api.interactions.modals.Modal.create("report_form", reports.text("modalTitle")).addActionRow(nick).addActionRow(description).addActionRow(incidentTime).build()).queue();
            return;
        }
        if (componentId.startsWith(ReportService.PREFIX) && reports != null) {
            var member = event.getMember();
            String moderatorName = member == null ? event.getUser().getEffectiveName() : member.getEffectiveName();
            acknowledgeReport(event,hook -> {
                reports.action(BindingType.DISCORD, event.getUser().getId(), moderatorName, componentId, view -> {
                    replyReportPrivately(hook,event.getUser().getId(),view);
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
        if (privateMenu != null && PrivateBotMenu.handles(event.getModalId())) {
            var input = event.getValue("value");
            showPrivates(event, event.getModalId(), input == null ? "" : input.getAsString());
            return;
        }
        if(event.getModalId().startsWith("report_duration:") && reports != null) {
            String context=event.getModalId().substring("report_duration:".length());
            String[] values=context.split(":");
            acknowledgeReport(event,hook -> reports.customDuration(BindingType.DISCORD,event.getUser().getId(),Long.parseLong(values[0]),values[1],event.getValue("duration").getAsString().trim(),view -> hook.sendMessageEmbeds(DiscordReports.embed(view,reports.config())).setEphemeral(true).setComponents(DiscordReports.rows(view,reports.config())).queue()));
            return;
        }

        if(event.getModalId().startsWith("report_reason:") && reports != null) {
            String[] context=event.getModalId().split(":");
            acknowledgeReport(event,hook -> reports.submitReason(BindingType.DISCORD,event.getUser().getId(),Long.parseLong(context[1]),context[2],Long.parseLong(context[3]),event.getValue("reason").getAsString(),view -> hook.sendMessageEmbeds(DiscordReports.embed(view,reports.config())).setEphemeral(true).setComponents(DiscordReports.rows(view,reports.config())).queue()));
            return;
        }

        if (event.getModalId().equals("report_form") && reports != null) {
            acknowledgeReport(event,hook -> reports.discordForm(event.getUser().getId(), event.getGuild()==null?"":event.getChannel().getId(), event.getValue("offender").getAsString().trim(), event.getValue("description").getAsString().trim(), event.getValue("incidentTime")==null?"":event.getValue("incidentTime").getAsString().trim(), view -> replyReportPrivately(hook,event.getUser().getId(),view)));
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
            menu.replyMenu(event, () -> learnAdmin(event.getUser()));
        }
    }

    @Override
    public void onMessageReceived(MessageReceivedEvent event) {
        if (event.getAuthor().isBot()) return;
        if(event.isFromGuild()) {
            if(captureDiscordEvidence && reports!=null && reports.config().enabled && !event.getMessage().getAttachments().isEmpty()) {
                List<ReportService.Upload> uploads=event.getMessage().getAttachments().stream().map(file -> new ReportService.Upload(file.getFileName(),file.getSize(),()-> {
                    try(var stream=file.getProxy().download().get()) { return stream.readAllBytes(); }
                })).toList();
                reports.ticketEvidence(event.getChannel().getId(),event.getAuthor().getId(),uploads,view -> event.getAuthor().openPrivateChannel().queue(channel -> channel.sendMessageEmbeds(DiscordReports.embed(view,reports.config())).setAllowedMentions(List.of()).queue()));
            }
            return;
        }
        learnAdmin(event.getAuthor());
        String userId = event.getAuthor().getId();
        String text = event.getMessage().getContentRaw();
        if (menu.isMenuText(text.trim())) {
            menu.sendMenu(event.getChannel(), userId);
            return;
        }
        if (!event.getMessage().getAttachments().isEmpty() && skinsMenu.hasPendingPng(userId)) {
            skinsMenu.handlePrivateMessage(event);
            return;
        }
        if (reports != null && reports.config().enabled) {
            List<ReportService.Upload> uploads = event.getMessage().getAttachments().stream()
                    .map(a -> new ReportService.Upload(a.getFileName(), a.getSize(), () -> {
                        try (var stream = a.getProxy().download().get()) { return stream.readAllBytes(); }
                    })).toList();
            reports.message(BindingType.DISCORD, userId, text, uploads,
                    view -> {
                        var reply = event.getChannel().sendMessageEmbeds(DiscordReports.embed(view,reports.config())).setAllowedMentions(List.of()).setComponents(DiscordReports.rows(view,reports.config()));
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

    private void handlePrivateInput(MessageReceivedEvent event) {
        if (skinsMenu.hasPendingPng(event.getAuthor().getId())) {
            skinsMenu.handlePrivateMessage(event);
            return;
        }
        messageHandler.handlePrivateMessage(event);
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

    private void replyReportPrivately(net.dv8tion.jda.api.interactions.InteractionHook hook,String user,z.caAuth.reports.ReportTransport.View view) {
        hook.editOriginalEmbeds(DiscordReports.embed(view,reports.config())).setAllowedMentions(List.of()).setComponents(DiscordReports.rows(view,reports.config())).queue(sent -> {
            for(var evidence:view.evidence()) hook.sendFiles(FileUpload.fromData(evidence.bytes(),evidence.name())).setEphemeral(true).queue();
        },failure -> {
            plugin.getLogger().warning("Discord private report reply failed: "+failure.getClass().getSimpleName());
        });
    }

    private void learnAdmin(User user) {
        titulService.admins().learn(BindingType.DISCORD, user.getId(), user.getName());
    }
}
