package de.antiesp;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

public final class AntiEspPlugin extends JavaPlugin {
    private FakeManager manager;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        mergeMissingConfigDefaults();
        ensureSecret();

        manager = new FakeManager(this);
        getServer().getPluginManager().registerEvents(new Listeners(manager), this);
        getServer().getScheduler().runTaskTimer(this, manager::tick, 1L, 1L);
        manager.resendAll();

        getLogger().info("AntiESP wurde aktiviert (Paper 1.21.10 / Java 25).");
    }

    @Override
    public void onDisable() {
        if (manager != null) {
            manager.restoreAll();
        }
    }

    private void mergeMissingConfigDefaults() {
        var config = getConfig();
        var defaults = config.getDefaults();
        if (defaults == null) {
            getLogger().warning("Konfigurations-Standardwerte konnten nicht geladen werden.");
            return;
        }

        List<String> paths = new ArrayList<>(defaults.getKeys(true));
        // Copy only missing leaf values. Custom values and unknown custom keys stay intact.
        for (String path : paths) {
            if (!defaults.isConfigurationSection(path) && !config.contains(path, true)) {
                config.set(path, defaults.get(path));
            }
        }

        // Copy explanatory comments for newly introduced settings as well, so older
        // installations receive the same documented config.yml as fresh installations.
        for (String path : paths) {
            if (config.getComments(path).isEmpty()) {
                List<String> comments = defaults.getComments(path);
                if (!comments.isEmpty()) config.setComments(path, comments);
            }
            if (config.getInlineComments(path).isEmpty()) {
                List<String> comments = defaults.getInlineComments(path);
                if (!comments.isEmpty()) config.setInlineComments(path, comments);
            }
        }

        // Config version is internal metadata and must advance during additive migrations.
        int currentVersion = config.getInt("config-version", 0);
        int targetVersion = defaults.getInt("config-version", currentVersion);
        if (currentVersion < targetVersion) {
            config.set("config-version", targetVersion);
        }
        saveConfig();
    }

    private void ensureSecret() {
        if (getConfig().getLong("secret") != 0L) return;

        SecureRandom random = new SecureRandom();
        long secret;
        do {
            secret = random.nextLong();
        } while (secret == 0L);

        getConfig().set("secret", secret);
        saveConfig();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (manager == null) return true;

        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            manager.restoreAll();
            reloadConfig();
            mergeMissingConfigDefaults();
            ensureSecret();
            manager.loadSettings();
            manager.resendAll();
            sender.sendMessage("AntiESP neu geladen.");
            return true;
        }

        if (args.length == 1 && args[0].equalsIgnoreCase("stats")) {
            sender.sendMessage(manager.stats());
            return true;
        }

        return false;
    }
}
