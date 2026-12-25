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
        if (getConfig().getLong("secret") == 0) {
            long secret;
            do {
                secret = new SecureRandom().nextLong();
            } while (secret == 0L);
            getConfig().set("secret", secret);
            saveConfig();
        }
        manager = new FakeManager(this);
        getServer().getPluginManager().registerEvents(new Listeners(manager), this);
        getServer().getScheduler().runTaskTimer(this, manager::tick, 1L, 1L);
        manager.resendAll();
    }

    @Override
    public void onDisable() {
        if (manager != null) manager.restoreAll();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (manager == null) return true;
        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            manager.restoreAll();
            reloadConfig();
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
