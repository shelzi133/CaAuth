package z.caAuth.bots.discord;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.interactions.components.buttons.Button;
import net.dv8tion.jda.api.interactions.components.ActionRow;
import net.dv8tion.jda.api.utils.FileUpload;
import z.caAuth.reports.Report;
import z.caAuth.reports.ReportService;
import z.caAuth.reports.ReportTransport;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

public final class DiscordReports implements ReportTransport {
    private final JDA jda;
    private final ReportService service;

    public DiscordReports(JDA jda, ReportService service) {
        this.jda = jda;
        this.service = service;
    }

    public void publish() {
        String id = service.config().discordChannelId.trim();
        TextChannel channel = jda.getTextChannelById(id);
        if (channel == null) throw new IllegalStateException("Report publication channel unavailable");
        View view = service.publication();
        channel.sendMessageEmbeds(embed(view,service.config())).setAllowedMentions(List.of()).setComponents(rows(view,service.config())).complete();
    }

    @Override
    public void send(String user, View view) {
        var target = jda.retrieveUserById(user).complete().openPrivateChannel().complete();
        target.sendMessageEmbeds(embed(view,service.config())).setAllowedMentions(List.of()).setComponents(rows(view,service.config())).complete();
        for (var evidence : view.evidence()) target.sendFiles(FileUpload.fromData(evidence.bytes(), evidence.name())).complete();
    }

    @Override
    public String createTicket(Report report, View summary, Set<String> admins) throws Exception {
        TextChannel publication = jda.getTextChannelById(service.config().discordChannelId.trim());
        if (publication == null) throw new IllegalStateException("Report publication channel unavailable");
        Guild guild = publication.getGuild();
        String name = channelName(service.format("ticketName",report,java.util.Map.of()),report.id());
        var action = guild.createTextChannel(name)
                .addRolePermissionOverride(guild.getIdLong(), null, EnumSet.of(Permission.VIEW_CHANNEL))
                .addMemberPermissionOverride(jda.getSelfUser().getIdLong(), EnumSet.of(Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND, Permission.MESSAGE_HISTORY, Permission.MANAGE_CHANNEL, Permission.MESSAGE_ATTACH_FILES), null)
                .addMemberPermissionOverride(Long.parseLong(report.reporterId()), EnumSet.of(Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND, Permission.MESSAGE_HISTORY, Permission.MESSAGE_ATTACH_FILES), null);
        String categoryId = service.config().discordCategoryId.trim();
        if (!categoryId.isEmpty()) {
            var category = guild.getCategoryById(categoryId);
            if (category == null) throw new IllegalStateException("Report category unavailable");
            action = action.setParent(category);
        }
        for (String admin : admins) {
            try {
                action = action.addMemberPermissionOverride(Long.parseLong(admin), EnumSet.of(Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND, Permission.MESSAGE_HISTORY, Permission.MESSAGE_ATTACH_FILES), null);
            } catch (NumberFormatException ignored) {
            }
        }
        TextChannel ticket = action.complete();
        try {
            ticket.sendMessageEmbeds(embed(summary,service.config())).setAllowedMentions(List.of()).setComponents(rows(summary,service.config())).complete();
            for (var evidence : summary.evidence()) ticket.sendFiles(FileUpload.fromData(evidence.bytes(), evidence.name())).complete();
            return ticket.getId();
        } catch (Exception e) {
            ticket.delete().complete();
            throw e;
        }
    }

    public static String channelName(String template,long id) {
        String name=template.toLowerCase(java.util.Locale.ROOT).replaceAll("[^\\p{L}\\p{N}_-]","-");
        if(name.isBlank()) name="report-"+id;
        return name.substring(0,Math.min(100,name.length()));
    }

    @Override
    public void deleteTicket(String channel) {
        TextChannel ticket = jda.getTextChannelById(channel);
        if (ticket != null) ticket.delete().complete();
    }

    public static net.dv8tion.jda.api.entities.MessageEmbed embed(View view,z.caAuth.config.ReportsConfig config) {
        String color=view.text().startsWith("✅")?config.discordSuccessColor:view.text().startsWith("❌")?config.discordErrorColor:config.discordInfoColor;
        return new net.dv8tion.jda.api.EmbedBuilder().setColor(java.awt.Color.decode(color)).setDescription(view.text()).build();
    }

    public static List<ActionRow> rows(View view,z.caAuth.config.ReportsConfig config) {
        List<Choice> choices=view.choices();
        int perRow=config.buttonsPerRow(view.stage(),z.caAuth.account.BindingType.DISCORD);
        List<ActionRow> result = new ArrayList<>();
        for (int i = 0; i < choices.size() && result.size() < 5; i += perRow) {
            List<Button> buttons = new ArrayList<>();
            for (Choice choice : choices.subList(i, Math.min(i + perRow, choices.size()))) {
                String action=choice.action().split(":")[1];
                String fallback=action.contains("reject")?config.discordRejectStyle:java.util.Set.of("back","menu","view","punish","list").contains(action)?config.discordBackStyle:config.discordActionStyle;
                var style=net.dv8tion.jda.api.interactions.components.buttons.ButtonStyle.valueOf(config.buttonStyles.getOrDefault(action,fallback).toUpperCase(java.util.Locale.ROOT));
                buttons.add(net.dv8tion.jda.api.interactions.components.buttons.Button.of(style,choice.action(),choice.label()));
            }
            result.add(ActionRow.of(buttons));
        }
        return result;
    }
}
