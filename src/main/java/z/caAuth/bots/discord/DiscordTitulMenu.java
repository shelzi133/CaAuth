package z.caAuth.bots.discord;

import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.interactions.components.ActionRow;
import net.dv8tion.jda.api.interactions.components.buttons.Button;
import net.dv8tion.jda.api.utils.FileUpload;
import net.dv8tion.jda.api.utils.messages.MessageCreateBuilder;
import net.dv8tion.jda.api.utils.messages.MessageCreateData;
import z.caAuth.account.BindingType;
import z.caAuth.config.DiscordBotMessages;
import z.caAuth.config.DiscordBotMessages.ButtonKey;
import z.caAuth.config.DiscordBotMessages.EmbedType;
import z.caAuth.config.SkinsBotMessages;
import z.caAuth.titul.TitulRequest;
import z.caAuth.titul.TitulService;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class DiscordTitulMenu {

    private static final String PREFIX = "titul_";
    private static final String ACTION_LIST = "list";
    private static final String ACTION_LIST_PAGE = "list_p_";
    private static final String ACTION_LIST_NEW = "listnew";
    private static final String ACTION_VIEW = "view_";
    private static final String ACTION_ACCEPT = "acc_";
    private static final String ACTION_REJECT = "rej_";
    private static final String ACTION_NOTIFY = "notify";
    private static final String PREVIEW_FILE = "titul.png";
    private static final int MAX_REQUESTS = 20;
    private static final int ROW_SIZE = 5;

    private final TitulService titulService;
    private final SkinsBotMessages botMessages;
    private final DiscordBotMessages messages;
    private final DiscordEmbeds embeds;

    public DiscordTitulMenu(TitulService titulService, SkinsBotMessages botMessages, DiscordBotMessages messages,
                            DiscordEmbeds embeds) {
        this.titulService = titulService;
        this.botMessages = botMessages;
        this.messages = messages;
        this.embeds = embeds;
    }

    public boolean isTitulCallback(String componentId) {
        return componentId != null && componentId.startsWith(PREFIX);
    }

    public Button menuButton(String userId) {
        if (!titulService.isAdminView(BindingType.DISCORD, userId)) {
            return null;
        }
        return embeds.button(botMessages.titul.discordMenuStyle, PREFIX + ACTION_LIST,
                titulService.menuLabel(botMessages.titul.menuButton));
    }

    public void handleButton(ButtonInteractionEvent event) {
        String userId = event.getUser().getId();
        boolean ephemeral = event.isFromGuild();
        if (!titulService.isAvailable()) {
            event.replyEmbeds(embeds.embed(EmbedType.ERROR, botMessages.titul.unavailable)).setEphemeral(ephemeral).queue();
            return;
        }
        if (!titulService.admins().isAdmin(BindingType.DISCORD, userId)) {
            event.replyEmbeds(embeds.embed(EmbedType.ERROR, botMessages.titul.noAccess)).setEphemeral(ephemeral).queue();
            return;
        }
        String action = event.getComponentId().substring(PREFIX.length());
        if (action.equals(ACTION_LIST)) {
            event.editMessageEmbeds(listEmbed()).setComponents(listRows(userId, 0)).setAttachments().queue();
        } else if (action.startsWith(ACTION_LIST_PAGE)) {
            int page = Math.max(0, parseId(action.substring(ACTION_LIST_PAGE.length())));
            event.editMessageEmbeds(listEmbed()).setComponents(listRows(userId, page)).setAttachments().queue();
        } else if (action.equals(ACTION_LIST_NEW)) {
            event.replyEmbeds(listEmbed()).setComponents(listRows(userId, 0)).setEphemeral(ephemeral).queue();
        } else if (action.equals(ACTION_NOTIFY)) {
            titulService.admins().toggleNotifying(BindingType.DISCORD, userId);
            event.editMessageEmbeds(listEmbed()).setComponents(listRows(userId, 0)).setAttachments().queue();
        } else if (action.startsWith(ACTION_VIEW)) {
            int id = parseId(action.substring(ACTION_VIEW.length()));
            event.deferReply(ephemeral).queue(hook -> {
                MessageCreateData details = details(id, botMessages.titul.details);
                hook.sendMessage(details != null ? details : result(EmbedType.ERROR, botMessages.titul.notFound))
                        .setEphemeral(ephemeral).queue();
            });
        } else if (action.startsWith(ACTION_ACCEPT)) {
            int id = parseId(action.substring(ACTION_ACCEPT.length()));
            event.editComponents(Collections.emptyList()).queue(hook -> titulService.accept(id).thenAccept(decision ->
                    hook.sendMessage(decisionMessage(decision, botMessages.titul.accepted))
                            .setEphemeral(ephemeral).queue()));
        } else if (action.startsWith(ACTION_REJECT)) {
            int id = parseId(action.substring(ACTION_REJECT.length()));
            event.editComponents(Collections.emptyList()).queue(hook ->
                    hook.sendMessage(decisionMessage(titulService.reject(id), botMessages.titul.rejected))
                            .setEphemeral(ephemeral).queue());
        } else {
            event.replyEmbeds(embeds.embed(EmbedType.ERROR, messages.getMenuUnknownAction())).setEphemeral(ephemeral).queue();
        }
    }

    public MessageCreateData notification(TitulRequest request) {
        return details(request.id(), botMessages.titul.newRequest);
    }

    private MessageEmbed listEmbed() {
        List<TitulRequest> pending = titulService.pending();
        String template = pending.isEmpty() ? botMessages.titul.listEmpty : botMessages.titul.listTitle;
        return embeds.embed(EmbedType.INFO, titulService.format(template, null));
    }

    private List<ActionRow> listRows(String userId, int requestedPage) {
        List<TitulRequest> all = titulService.pending();
        int perRow = Math.max(1, Math.min(5, botMessages.titul.discordButtonsPerRow));
        int pageSize = Math.min(Math.max(1, botMessages.titul.discordPageSize), perRow * 4);
        int totalPages = Math.max(1, (all.size() + pageSize - 1) / pageSize);
        int page = Math.max(0, Math.min(requestedPage, totalPages - 1));
        int from = page * pageSize;
        int to = Math.min(from + pageSize, all.size());

        List<Button> buttons = new ArrayList<>();
        for (int i = from; i < to; i++) {
            TitulRequest request = all.get(i);
            buttons.add(embeds.button(botMessages.titul.discordRequestStyle, PREFIX + ACTION_VIEW + request.id(),
                    label(titulService.format(botMessages.titul.listButton, request))));
        }
        List<ActionRow> rows = new ArrayList<>();
        for (int i = 0; i < buttons.size(); i += perRow) {
            rows.add(ActionRow.of(buttons.subList(i, Math.min(i + perRow, buttons.size()))));
        }
        List<Button> controls = new ArrayList<>();
        if (page > 0) {
            controls.add(embeds.button(ButtonKey.MENU_BACK, PREFIX + ACTION_LIST_PAGE + (page - 1), "◀"));
        }
        if (page + 1 < totalPages) {
            controls.add(embeds.button(ButtonKey.MENU_BACK, PREFIX + ACTION_LIST_PAGE + (page + 1), "▶"));
        }
        boolean notifying = titulService.admins().isNotifying(BindingType.DISCORD, userId);
        controls.add(embeds.button(botMessages.controls.notificationStyle, PREFIX + ACTION_NOTIFY,
                notifying ? "🔔 Уведомления: ВКЛ" : "🔕 Уведомления: ВЫКЛ"));
        controls.add(embeds.button(ButtonKey.MENU_BACK, DiscordMenu.PREFIX + "back", messages.getMenuBackButton()));
        rows.add(ActionRow.of(controls));
        return rows;
    }

    private MessageCreateData details(int id, String template) {
        TitulRequest request = titulService.find(id);
        if (request == null) {
            return null;
        }
        byte[] preview = titulService.preview(id);
        String text = titulService.format(template, request);
        MessageCreateBuilder builder = new MessageCreateBuilder();
        if (preview != null) {
            builder.setEmbeds(new EmbedBuilder(embeds.embed(EmbedType.WARNING, text))
                    .setImage("attachment://" + PREVIEW_FILE).build());
            builder.setFiles(FileUpload.fromData(preview, PREVIEW_FILE));
        } else {
            builder.setEmbeds(embeds.embed(EmbedType.WARNING, text + "\n\n" + botMessages.titul.previewMissing));
        }
        builder.setComponents(ActionRow.of(
                embeds.button(botMessages.titul.discordAcceptStyle, PREFIX + ACTION_ACCEPT + id,
                        botMessages.titul.acceptButton),
                embeds.button(botMessages.titul.discordRejectStyle, PREFIX + ACTION_REJECT + id,
                        botMessages.titul.rejectButton),
                listNewButton()));
        return builder.build();
    }

    private MessageCreateData decisionMessage(TitulService.Decision decision, String doneTemplate) {
        return switch (decision.status()) {
            case DONE -> result(EmbedType.SUCCESS, titulService.format(doneTemplate, decision.request()));
            case LIMIT -> result(EmbedType.ERROR, titulService.format(botMessages.titul.limit, decision.request()));
            case FAILED -> result(EmbedType.ERROR, decision.request() == null ? botMessages.titul.unavailable
                    : titulService.format(botMessages.titul.failed, decision.request()));
            case NOT_FOUND -> result(EmbedType.ERROR, botMessages.titul.notFound);
            case UNAVAILABLE -> result(EmbedType.ERROR, botMessages.titul.unavailable);
        };
    }

    private MessageCreateData result(EmbedType type, String text) {
        return new MessageCreateBuilder()
                .setEmbeds(embeds.embed(type, text))
                .setComponents(ActionRow.of(listNewButton()))
                .build();
    }

    private Button listNewButton() {
        return embeds.button(botMessages.titul.discordRequestStyle, PREFIX + ACTION_LIST_NEW,
                botMessages.titul.listBackButton);
    }

    private String label(String text) {
        return text.length() > 80 ? text.substring(0, 80) : text;
    }

    private int parseId(String raw) {
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
