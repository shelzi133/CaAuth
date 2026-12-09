package z.caAuth.commands;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import revxrsal.commands.annotation.CommandPlaceholder;
import z.caAuth.config.AuthMessagesConfig;
import z.caAuth.util.Colors;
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

@Command({"caauth db", "caau db"})
@CommandPermission("caauth.admin")
public class DatabaseCommands {
    private final CaAuth plugin;
    private final AccountRepository storage;

    private final AuthMessagesConfig messages;

    public DatabaseCommands(CaAuth plugin, AccountRepository storage, AuthMessagesConfig messages) {
        this.messages = messages;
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

    @CommandPlaceholder
    public void usage(BukkitCommandActor actor) {
        actor.sender().sendMessage(messages.getDatabaseUsage());
    }

    private interface Operation {
        String run() throws Exception;
    }

    private void execute(BukkitCommandActor actor, Operation operation) {
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            String result;
            try {
                result = operation.run();
            } catch (AccountRepository.DatabaseCommandException e) {
                result = messages.getErrorPrefix() + switch (e.reason) {
                    case INVALID_NAME -> messages.database.invalidName;
                    case BACKUP_MISSING -> messages.database.backupMissing;
                    case MYSQL_DISABLED -> messages.database.mysqlDisabled;
                    case LOCAL_MISSING -> messages.database.localMissing;
                    case PLAYER_MISSING -> messages.database.playerMissing;
                    case AMBIGUOUS_PLAYER -> messages.database.ambiguousPlayer;
                };
            } catch (FileAlreadyExistsException e) {
                result = messages.getErrorPrefix() + messages.database.backupExists;
            } catch (Exception e) {
                plugin.getLogger().log(Level.WARNING, "Ошибка операции с базой CaAuth", e);
                result = messages.getErrorPrefix() + messages.database.error.replace("{error}", e.toString());
            }
            String message = Colors.colorize(result);
            plugin.getServer().getScheduler().runTask(plugin, () -> actor.sender().sendMessage(message));
        });
    }

    @Subcommand("delete")
    public void delete(BukkitCommandActor actor, String nick) {
        execute(actor, () -> {
            AccountRepository.DeletedPlayerInfo deleted = storage.deletePlayer(nick);
            plugin.bindingService().kickDeletedAccount(deleted.uuid(), deleted.name(), deleted.discordId(), deleted.twinks());
            return messages.database.deleted.replace("{player}", nick);
        });
    }

    @Subcommand("save")
    public void save(BukkitCommandActor actor, @Optional @SuggestWith(NewBackupName.class) String name) {
        execute(actor, () -> messages.database.saved.replace("{name}", storage.save(name)));
    }

    @Subcommand("restore")
    public void restore(BukkitCommandActor actor, @Optional @SuggestWith(BackupNames.class) String name) {
        execute(actor, () -> {
            if (name == null) {
                List<String> backups = storage.backups();
                return backups.isEmpty() ? messages.database.empty
                        : messages.database.backups.replace("{names}", String.join(", ", backups));
            }
            storage.restore(name);
            return messages.database.restored.replace("{name}", name);
        });
    }

    @Subcommand("import")
    public void importDatabase(BukkitCommandActor actor) {
        execute(actor, () -> {
            storage.transfer(true);
            return messages.database.imported;
        });
    }

    @Subcommand("export")
    public void exportDatabase(BukkitCommandActor actor) {
        execute(actor, () -> {
            storage.transfer(false);
            return messages.database.exported;
        });
    }
}
