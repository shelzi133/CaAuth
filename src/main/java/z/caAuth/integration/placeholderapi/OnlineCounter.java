package z.caAuth.integration.placeholderapi;

import me.clip.placeholderapi.PlaceholderAPI;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.metadata.MetadataValue;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.List;

public class OnlineCounter {

    private static final String VANISH_PLACEHOLDER = "%vanish_playercount%";

    private final Plugin plugin;

    public OnlineCounter(Plugin plugin) {
        this.plugin = plugin;
    }

    public int count() {
        List<Player> players = new ArrayList<>(Bukkit.getOnlinePlayers());
        if (players.isEmpty()) {
            return 0;
        }

        if (Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            Player viewer = players.stream()
                    .filter(p -> !p.isOp()
                            && !p.hasPermission("vanish.show")
                            && !p.hasPermission("sv.see")
                            && !p.hasPermission("pv.see")
                            && !p.hasPermission("essentials.vanish.see"))
                    .findFirst()
                    .orElse(null);
            if (viewer != null) {
                try {
                    String parsed = PlaceholderAPI.setPlaceholders(viewer, VANISH_PLACEHOLDER);
                    if (parsed != null && !parsed.equals(VANISH_PLACEHOLDER)) {
                        return Integer.parseInt(parsed.trim());
                    }
                } catch (NumberFormatException ignored) {
                } catch (Throwable t) {
                    plugin.getLogger().warning("Ошибка плейсхолдера " + VANISH_PLACEHOLDER + ": " + t);
                }
            }
        }

        return countVisiblePlayers(players);
    }

    private int countVisiblePlayers(List<Player> players) {
        long hidden = players.stream()
                .filter(OnlineCounter::isVanished)
                .count();
        return (int) (players.size() - hidden);
    }

    private static boolean isVanished(Player player) {
        for (MetadataValue meta : player.getMetadata("vanished")) {
            if (meta.asBoolean()) {
                return true;
            }
        }
        return false;
    }
}
