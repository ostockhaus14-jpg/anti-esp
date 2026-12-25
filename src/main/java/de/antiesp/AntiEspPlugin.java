package de.antiesp;

import java.security.SecureRandom;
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
        // Add new settings to older config.yml files without replacing custom values.
        getConfig().options().copyDefaults(true);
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
