package z.caAuth.integration.flectone;

import com.google.gson.Gson;
import net.flectone.pulse.FlectonePulse;
import net.flectone.pulse.constant.ModuleName;
import net.flectone.pulse.model.entity.FPlayer;
import net.flectone.pulse.model.value.Moderation;
import net.flectone.pulse.module.command.ban.BanModule;
import net.flectone.pulse.platform.sender.ProxySender;
import net.flectone.pulse.service.FPlayerService;
import net.flectone.pulse.service.ModerationService;
import z.caAuth.account.AccountManager;
import z.caAuth.account.AccountRepository;
import z.caAuth.account.AccountRepository.LinkedBan;
import z.caAuth.account.BindingType;
import z.caAuth.config.FpConfig;
import z.caAuth.config.FpMessages;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;

import static net.flectone.pulse.model.value.Moderation.Type.BAN;

public final class LinkedBans {
    @FunctionalInterface
    public interface Delivery {
        void send(BindingType type, String bindingId, String message);
    }

    private final Logger logger;
    private final AccountManager accounts;
    private final AccountRepository storage;
    private final BooleanSupplier enabled;
    private final Supplier<FpConfig> settings;
    private final Supplier<FpMessages> messages;
    private final Delivery delivery;
    private final FPlayerService players;
    private final ModerationService moderation;
    private final BanModule module;
    private final ProxySender proxy;
    private final Gson gson = new Gson();

    LinkedBans(Logger logger, AccountManager accounts, AccountRepository storage, BooleanSupplier enabled,
               Supplier<FpConfig> settings, Supplier<FpMessages> messages, Delivery delivery, FlectonePulse pulse) {
        this.logger = logger;
        this.accounts = accounts;
        this.storage = storage;
        this.enabled = enabled;
        this.settings = settings;
        this.messages = messages;
        this.delivery = delivery;
        players = pulse.get(FPlayerService.class);
        moderation = pulse.get(ModerationService.class);
        module = pulse.get(BanModule.class);
        proxy = pulse.get(ProxySender.class);
    }

    private Map<UUID, String> family(UUID owner) {
        Map<UUID, String> members = new LinkedHashMap<>();
        members.put(owner, accounts.getPlayerName(owner));
        accounts.getTwinks(owner).forEach(twink -> members.put(twink.uuid(), twink.name()));
        return members;
    }

    public String blockedMessage(BindingType type, String bindingId) {
        if (!enabled.getAsBoolean() || !settings.get().blockBotDuringBan) return null;
        UUID owner = accounts.getPlayerByBinding(type, bindingId);
        if (owner == null) return null;
        for (UUID member : family(owner).keySet()) {
            FPlayer player = players.getFPlayer(member);
            if (player.isUnknown()) continue;
            Moderation ban = moderation.getValid(player, BAN, Integer.MAX_VALUE, 0).stream()
                    .filter(Moderation::isActive).findFirst().orElse(null);
            if (ban == null) continue;
            LinkedBan link = storage.linkedBan(ban.id(), ban.date());
            String name = link == null ? player.name() : link.name();
            String moderator = link == null || link.moderator() == null ? moderatorName(ban) : link.moderator();
            return notice(type, name, ban, moderator);
        }
        return null;
    }

    void reportedBan(UUID playerId, int id, String moderatorName) {
        if (!enabled.getAsBoolean()) return;
        FPlayer player = players.getFPlayer(playerId);
        moderation.getValid(BAN, id).filter(ban -> ban.player() == player.id() && ban.type() == BAN)
                .ifPresent(ban -> issued(player, ban, moderatorName));
    }

    synchronized void issued(FPlayer source, Moderation ban, String moderatorName) {
        if (!enabled.getAsBoolean() || !ban.isActive() || !accounts.isAccountBound(source.uuid())) return;
        if (moderation.getValid(BAN, ban.id()).filter(Moderation::isActive).isEmpty()) return;
        UUID owner = accounts.getOwner(source.uuid());
        if (owner == null) owner = source.uuid();
        BindingType type = accounts.getBindingType(owner);
        String bindingId = accounts.getBindingId(owner);
        storage.pruneExpiredBans();
        boolean first = storage.linkedBan(ban.id(), ban.date()) == null;
        if (first) remember(source, source, ban, ban, moderatorName);

        if (settings.get().banLinkedAccounts) {
            Set<UUID> copied = storage.bansFrom(source.uuid()).stream()
                    .filter(link -> link.sourceId() == ban.id() && link.date() == ban.date())
                    .map(LinkedBan::player).collect(Collectors.toSet());
            for (var member : family(owner).entrySet()) {
                if (member.getKey().equals(source.uuid()) || copied.contains(member.getKey())) continue;
                try {
                    copy(source, ban, moderatorName, member.getKey(), member.getValue());
                } catch (RuntimeException error) {
                    logger.log(Level.WARNING, "Не удалось применить связанный бан к " + member.getKey(), error);
                }
            }
        }
        if (first && settings.get().notifyOnBan && type != null && bindingId != null) {
            String text = notice(type, source.name(), ban, moderatorName == null ? moderatorName(ban) : moderatorName);
            delivery.send(type, bindingId, text);
        }
    }

    private void copy(FPlayer source, Moderation ban, String moderatorName, UUID uuid, String name) {
        FPlayer target = players.getFPlayer(uuid);
        if (target.isUnknown() && name != null && !name.isBlank()) target = players.saveOrUpdate(uuid, name, null, false);
        if (target.isUnknown()) throw new IllegalStateException("Игрок не найден в FlectonePulse");
        Moderation copy = moderation.add(target, ban.date(), ban.time(), ban.reason(), ban.moderator(), BAN, ban.server());
        if (copy == null) throw new IllegalStateException("FlectonePulse отклонил связанный бан");
        try {
            remember(target, source, copy, ban, moderatorName);
        } catch (RuntimeException error) {
            moderation.invalidate(target, BAN, copy.id(), copy.server());
            throw error;
        }
        module.kick(copy);
        syncProxy(target, copy);
    }

    private void remember(FPlayer player, FPlayer source, Moderation row, Moderation original, String moderator) {
        storage.saveLinkedBan(new LinkedBan(row.id(), row.date(), player.uuid(), original.id(), source.uuid(),
                source.name(), moderator, row.time()));
    }

    synchronized void revoked(FPlayer source, Moderation unban) {
        if (!enabled.getAsBoolean()) return;
        // Release all sibling bans in the same linked-ban group regardless of whether main or twink was unbanned.
        var related = storage.bansRelatedTo(source.uuid());
        Set<Integer> revokedGroups = related.stream()
                .filter(link -> link.player().equals(source.uuid()))
                .filter(link -> moderation.getValid(BAN, link.id()).isEmpty())
                .map(LinkedBan::sourceId)
                .collect(Collectors.toSet());
        if (revokedGroups.isEmpty()) {
            // Also handle the case where source was unbanned directly and its source row was already pruned.
            related.stream()
                    .filter(link -> link.source().equals(source.uuid()))
                    .filter(link -> moderation.getValid(BAN, link.sourceId()).isEmpty())
                    .map(LinkedBan::sourceId)
                    .forEach(revokedGroups::add);
        }
        if (revokedGroups.isEmpty()) return;

        for (LinkedBan link : related) {
            if (!revokedGroups.contains(link.sourceId()) || link.player().equals(source.uuid())) continue;
            FPlayer target = players.getFPlayer(link.player());
            if (target.isUnknown()) continue;
            Moderation copy = moderation.getValid(BAN, link.id()).filter(row -> row.type() == BAN
                    && row.date() == link.date() && row.player() == target.id() && row.isActive()).orElse(null);
            if (copy == null) continue;
            Moderation removed = moderation.remove(players.getFPlayer(unban.moderator()), target, BAN, copy.id(),
                    unban.reason(), copy.server());
            if (removed != null) syncProxy(target, removed);
        }
    }

    private void syncProxy(FPlayer player, Moderation row) {
        if (!module.config().filterByServer()) {
            proxy.send(player, ModuleName.UPDATE_CACHE_BAN, output -> output.writeUTF(gson.toJson(row)));
        }
    }

    private String moderatorName(Moderation ban) {
        FPlayer moderator = players.getFPlayer(ban.moderator());
        return moderator.isConsole() ? messages.get().personalBan.console : moderator.isUnknown() ? null : moderator.name();
    }

    private String notice(BindingType type, String player, Moderation ban, String moderator) {
        return new BanNotice(player, ban.reason(), ban.date(), ban.time(), moderator)
                .render(type, settings.get(), messages.get().personalBan);
    }
}
