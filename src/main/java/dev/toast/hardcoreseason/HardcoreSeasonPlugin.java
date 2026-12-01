package dev.toast.hardcoreseason;

import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.nio.file.Path;

public final class HardcoreSeasonPlugin extends JavaPlugin implements Listener {
    private SeasonController seasons;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        Path serverRoot = Bukkit.getWorldContainer().toPath().toAbsolutePath().normalize();
        String configured = getConfig().getString("archive-directory", "archives");
        Path archiveRoot = Path.of(configured == null ? "archives" : configured);
        if (!archiveRoot.isAbsolute()) {
            archiveRoot = serverRoot.resolve(archiveRoot);
        }
        SeasonState state = SeasonState.load(new java.io.File(getDataFolder(), "state.yml"));
        ArchiveStore store = new ArchiveStore(serverRoot, archiveRoot, getDataFolder().toPath().resolve("staging"));
        seasons = new SeasonController(this, state, store);
        seasons.start();

        HardcoreMenu menu = new HardcoreMenu(this, seasons);
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getPluginManager().registerEvents(menu, this);
        SeasonCommand command = new SeasonCommand(seasons, menu);
        var hardcoreCommand = getCommand("hardcore");
        if (hardcoreCommand != null) {
            hardcoreCommand.setExecutor(command);
            hardcoreCommand.setTabCompleter(command);
        }
        Bukkit.getScheduler().runTaskTimer(this, seasons::tick, 20L, 20L);
    }

    @Override
    public void onDisable() {
        if (seasons != null) {
            seasons.shutdown();
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        seasons.onDeath(event);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Bukkit.getScheduler().runTask(this, () -> {
            seasons.welcome(event.getPlayer());
            seasons.sendToPlay(event.getPlayer());
        });
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        seasons.adjustRespawn(event);
    }

    @EventHandler(ignoreCancelled = true)
    public void onPortal(PlayerPortalEvent event) {
        seasons.reroutePortal(event);
    }
}
