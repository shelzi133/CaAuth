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
import z.caAuth.account.AccountManager;
import z.caAuth.account.AccountRepository;
import z.caAuth.account.BindingType;
import z.caAuth.bots.discord.DiscordModeration;
import z.caAuth.config.FpConfig;
import z.caAuth.config.FpMessages;

import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.logging.Logger;

public final class FlectoneModerationListener implements PulseListener, AutoCloseable {
    private final FPlayerService players;
    private volatile DiscordModeration discord;
    private volatile LinkedBans linkedBans;
    private volatile boolean closed;

    private FlectoneModerationListener(DiscordModeration discord, FPlayerService players, LinkedBans linkedBans) {
        this.discord = discord;
        this.players = players;
        this.linkedBans = linkedBans;
    }

    public static FlectoneModerationListener register(DiscordModeration discord, Logger logger, AccountManager accounts,
            AccountRepository storage, BooleanSupplier enabled, Supplier<FpConfig> settings,
            Supplier<FpMessages> messages, LinkedBans.Delivery delivery) {
        var pulse = FlectonePulseAPI.getInstance();
        if (pulse == null || !pulse.isReady()) return null;

        var bans = new LinkedBans(logger, accounts, storage, enabled, settings, messages, delivery, pulse);
        var listener = new FlectoneModerationListener(discord, pulse.get(FPlayerService.class), bans);
        pulse.get(ListenerRegistry.class).registerPermanent(listener);
        return listener;
    }

    @Pulse(priority = Event.Priority.MONITOR, ignoreCancelled = true)
    public void onModeration(MessagePrepareEvent event) {
        if (closed) return;
        DiscordModeration bridge = discord;
        if (bridge == null) return;

        ModuleName module = event.moduleName();
        if (module != ModuleName.COMMAND_BAN && module != ModuleName.COMMAND_UNBAN && module != ModuleName.COMMAND_MUTE) return;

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
            var bans = linkedBans;
            if (bans != null) bans.issued(player, punishment, null);
        } else if (module == ModuleName.COMMAND_UNBAN && punishment.type() == Moderation.Type.UNBAN) {
            var bans = linkedBans;
            if (bans != null) bans.revoked(player, punishment);
        } else if (module == ModuleName.COMMAND_MUTE && punishment.type() == Moderation.Type.MUTE) {
            bridge.mute(player.uuid(), player.name(), punishment.reason(), punishment.time());
        }
    }

    public String blockedMessage(BindingType type, String id) {
        var bans = linkedBans;
        return bans == null ? null : bans.blockedMessage(type, id);
    }

    public void reportedBan(UUID player, int banId, String moderator) {
        var bans = linkedBans;
        if (bans != null) bans.reportedBan(player, banId, moderator);
    }

    @Pulse(ignoreCancelled = true)
    public void onStream(MessagePrepareEvent event) {
        if (closed) return;
        DiscordModeration bridge = discord;
        if (bridge == null || event.cancelled() || event.moduleName() != ModuleName.COMMAND_STREAM
                || event.eventMetadata().integration() == null
                || !(event.messageContext() instanceof StreamMessageContext context)
                || !(context.sender() instanceof FPlayer player) || player.isUnknown()) return;
        bridge.stream(player.name(), context.turned(), context.urls());
    }

    @Override
    public void close() {
        closed = true;
        discord = null;
        linkedBans = null;
    }
}
