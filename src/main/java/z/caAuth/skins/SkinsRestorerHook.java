package z.caAuth.skins;

import net.skinsrestorer.api.SkinsRestorerProvider;
import net.skinsrestorer.api.connections.model.MineSkinResponse;
import net.skinsrestorer.api.property.InputDataResult;
import net.skinsrestorer.api.property.SkinIdentifier;
import net.skinsrestorer.api.property.SkinProperty;
import net.skinsrestorer.api.property.SkinType;
import net.skinsrestorer.api.property.SkinVariant;
import org.bukkit.entity.Player;
import z.caAuth.account.SkinProfile;
import z.caAuth.skins.SkinService.SkinData;

import java.util.Optional;
import java.util.UUID;

final class SkinsRestorerHook {

    private SkinsRestorerHook() {
    }

    static SkinData fromPng(byte[] png) throws Exception {
        return fromPng(UUID.randomUUID(), 0, png);
    }

    static SkinData fromPng(UUID owner, int slot, byte[] png) throws Exception {
        MineSkinResponse response = SkinsRestorerProvider.get().getMineSkinAPI().genSkin(png, SkinVariant.CLASSIC);
        SkinProperty property = response.getProperty();
        String customId = slot > 0
                ? "caauth_" + owner.toString().replace("-", "") + "_" + slot
                : UUID.randomUUID().toString();
        SkinsRestorerProvider.get().getSkinStorage().setCustomSkinData(customId, property);
        return data(SkinIdentifier.ofCustom(customId), property);
    }

    static void removeCustomSkin(String skinId) {
        if (skinId == null || skinId.isBlank()) {
            return;
        }
        try {
            SkinsRestorerProvider.get().getSkinStorage().removeSkinData(SkinIdentifier.ofCustom(skinId));
        } catch (Throwable ignored) {
        }
    }

    static SkinData fromInput(String input) throws Exception {
        Optional<InputDataResult> found = SkinsRestorerProvider.get().getSkinStorage().findOrCreateSkinData(input);
        if (found.isEmpty()) {
            return null;
        }
        InputDataResult result = found.get();
        return data(result.getIdentifier(), result.getProperty());
    }

    static void wear(UUID target, Player online, SkinProfile profile) {
        SkinIdentifier identifier = SkinIdentifier.of(profile.skinId(), SkinVariant.valueOf(profile.variant()),
                SkinType.valueOf(profile.skinType()));
        SkinsRestorerProvider.get().getPlayerStorage().setSkinIdOfPlayer(target, identifier);
        if (online != null) {
            SkinsRestorerProvider.get().getSkinApplier(Player.class).applySkin(online, identifier);
        }
    }

    private static SkinData data(SkinIdentifier identifier, SkinProperty property) {
        String variant = identifier.getSkinVariant() != null
                ? identifier.getSkinVariant().name() : SkinVariant.CLASSIC.name();
        return new SkinData(identifier.getIdentifier(), identifier.getSkinType().name(), variant,
                property.getValue(), property.getSignature());
    }
}
