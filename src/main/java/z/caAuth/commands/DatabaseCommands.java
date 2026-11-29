package z.caAuth.commands;

import java.io.IOException;
import java.util.Collection;
import java.util.List;
import java.util.logging.Level;
import org.bukkit.plugin.java.JavaPlugin;
import revxrsal.commands.annotation.Command;
import revxrsal.commands.annotation.Optional;
import revxrsal.commands.annotation.Subcommand;
import revxrsal.commands.annotation.SuggestWith;
import revxrsal.commands.autocomplete.SuggestionProvider;
import revxrsal.commands.bukkit.actor.BukkitCommandActor;
import revxrsal.commands.bukkit.annotation.CommandPermission;
import revxrsal.commands.node.ExecutionContext;
import z.caAuth.CaAuth;
import z.caAuth.account.AccountRepository;

@Command({"caau db", "caauth db"})
@CommandPermission("caauth.admin")
public class DatabaseCommands {
    private final CaAuth plugin;
    private final AccountRepository storage;

    public DatabaseCommands(CaAuth plugin, AccountRepository storage) {
        this.plugin = plugin;
        this.storage = storage;
    }

    public static class BackupNames implements SuggestionProvider<BukkitCommandActor> {
        public Collection<String> getSuggestions(ExecutionContext<BukkitCommandActor> context) {
            try {
                return JavaPlugin.getPlugin(CaAuth.class).accountRepository().backups();
            } catch (IOException e) {
                return List.of();
            }
        }
    }

    public static class NewBackupName implements SuggestionProvider<BukkitCommandActor> {
        public Collection<String> getSuggestions(ExecutionContext<BukkitCommandActor> context) {
            return List.of(AccountRepository.generatedName());
        }
    }

    private interface Operation {
        String run() throws Exception;
    }

    private void execute(BukkitCommandActor actor, Operation operation) {
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            String result;
            try {
                result = operation.run();
            } catch (Exception e) {
                plugin.getLogger().log(Level.WARNING, "Ошибка операции с базой CaAuth", e);
                result = "Ошибка операции с базой: " + e.getMessage();
            }
            String message = result;
            plugin.getServer().getScheduler().runTask(plugin, () -> actor.sender().sendMessage(message));
        });
    }

    @Subcommand("delete")
    public void delete(BukkitCommandActor actor, String nick) {
        execute(actor, () -> {
            storage.deletePlayer(nick);
            return "Данные аккаунта удалены: " + nick;
        });
    }

    @Subcommand("save")
    public void save(BukkitCommandActor actor, @Optional @SuggestWith(NewBackupName.class) String name) {
        execute(actor, () -> "Сейв создан: " + storage.save(name));
    }

    @Subcommand("restore")
    public void restore(BukkitCommandActor actor, @Optional @SuggestWith(BackupNames.class) String name) {
        execute(actor, () -> {
            if (name == null) return "Доступные сейвы: " + String.join(", ", storage.backups());
            storage.restore(name);
            return "База восстановлена из сейва " + name;
        });
    }

    @Subcommand("import")
    public void importDatabase(BukkitCommandActor actor) {
        execute(actor, () -> {
            storage.transfer(true);
            return "Локальная база импортирована в MySQL";
        });
    }

    @Subcommand("export")
    public void exportDatabase(BukkitCommandActor actor) {
        execute(actor, () -> {
            storage.transfer(false);
            return "База MySQL экспортирована в локальную базу";
        });
    }
}
