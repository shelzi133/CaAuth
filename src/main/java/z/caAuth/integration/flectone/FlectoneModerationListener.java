package z.caAuth.integration.flectone;

import net.flectone.pulse.FlectonePulseAPI;
import net.flectone.pulse.annotation.Pulse;
import net.flectone.pulse.constant.ModuleName;
import net.flectone.pulse.listener.PulseListener;
import net.flectone.pulse.model.entity.FPlayer;
import net.flectone.pulse.model.event.Event;
import net.flectone.pulse.model.event.message.MessagePrepareEvent;
import net.flectone.pulse.model.event.message.context.ModerationMessageContext;
import net.flectone.pulse.model.value.Moderation;
import net.flectone.pulse.module.command.stream.model.StreamMessageContext;
import net.flectone.pulse.platform.registry.ListenerRegistry;
import net.flectone.pulse.service.FPlayerService;
import z.caAuth.bots.discord.DiscordModeration;

public final class FlectoneModerationListener implements PulseListener, AutoCloseable {
    private final FPlayerService players;
    private volatile DiscordModeration discord;

    private FlectoneModerationListener(DiscordModeration discord, FPlayerService players) {
        this.discord = discord;
        this.players = players;
    }

    public static FlectoneModerationListener register(DiscordModeration discord) {
        var pulse = FlectonePulseAPI.getInstance();
        if (pulse == null || !pulse.isReady()) return null;

        var listener = new FlectoneModerationListener(discord, pulse.get(FPlayerService.class));
        pulse.get(ListenerRegistry.class).registerPermanent(listener);
        return listener;
    }

    @Pulse(priority = Event.Priority.MONITOR, ignoreCancelled = true)
    public void onModeration(MessagePrepareEvent event) {
        DiscordModeration bridge = discord;
        if (bridge == null) return;

        ModuleName module = event.moduleName();
        if (module != ModuleName.COMMAND_BAN && module != ModuleName.COMMAND_MUTE) return;

        // The original command carries integration metadata. Target-only and proxy copies do not.
        if (event.eventMetadata().integration() == null
                || !(event.messageContext() instanceof ModerationMessageContext context)
                || !(context.sender() instanceof FPlayer player)
                || player.isUnknown()) return;

        Moderation punishment = context.moderation();
        if (!punishment.valid() || punishment.player() != player.id()) return;

        if (module == ModuleName.COMMAND_BAN && punishment.type() == Moderation.Type.BAN) {
            FPlayer moderator = players.getFPlayer(punishment.moderator());
            String moderatorName = moderator.isConsole() ? "Консоль" : moderator.isUnknown() ? null : moderator.name();
            bridge.ban(player.name(), punishment.reason(), punishment.time(), moderatorName);
        } else if (module == ModuleName.COMMAND_MUTE && punishment.type() == Moderation.Type.MUTE) {
            bridge.mute(player.uuid(), player.name(), punishment.reason(), punishment.time());
        }
    }

    @Pulse(ignoreCancelled = true)
    public void onStream(MessagePrepareEvent event) {
        DiscordModeration bridge = discord;
        if (bridge == null || event.cancelled() || event.moduleName() != ModuleName.COMMAND_STREAM
                || event.eventMetadata().integration() == null
                || !(event.messageContext() instanceof StreamMessageContext context)
                || !(context.sender() instanceof FPlayer player) || player.isUnknown()) return;
        bridge.stream(player.name(), context.turned(), context.urls());
    }

    @Override
    public void close() {
        discord = null;
    }
}
