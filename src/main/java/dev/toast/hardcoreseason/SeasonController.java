package dev.toast.hardcoreseason;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.GameMode;
import org.bukkit.GameRule;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.advancement.Advancement;
import org.bukkit.advancement.AdvancementProgress;
import org.bukkit.block.Block;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.util.Vector;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Level;

final class SeasonController {
    private enum Dimension { OVERWORLD, NETHER, END }

    private final HardcoreSeasonPlugin plugin;
    private final SeasonState state;
    private final ArchiveStore archives;
    private final long thresholdMillis;
    private final int countdownSeconds;
    private final boolean continueAfterArchive;
    private final PlayerBarChoices choices;
    private final java.util.Map<UUID, BossBar> bars = new java.util.HashMap<>();
    private boolean showBossBar;
    private boolean showBossBarTime;
    private BarColor bossBarColor;

    private World lobby;
    private Location lobbySafe;
    private World overworld;
    private World nether;
    private World end;
    private Location spawn;
    private boolean resetting;
    private boolean saving;
    private String resetTitle;
    private String resetSubtitle;
    private int unloadAttempts;
    private int lobbyUnloadAttempts;
    private Location startButton;
    private Location resetButton;
    private boolean startAfterClear;
    private boolean advanceToNext;
    private boolean archiveOnClear;
    private final java.util.Map<UUID, Location> pausedAt = new java.util.HashMap<>();
    private long lastTickAt;
    private long millisSinceSave;

    SeasonController(HardcoreSeasonPlugin plugin, SeasonState state, ArchiveStore archives) {
        this.plugin = plugin;
        this.state = state;
        this.archives = archives;
        this.thresholdMillis = (long) (plugin.getConfig().getDouble("threshold-hours", 12.0) * 3_600_000.0);
        this.countdownSeconds = Math.max(1, plugin.getConfig().getInt("countdown-seconds", 5));
        this.continueAfterArchive = plugin.getConfig().getBoolean("continue-after-archive", true);
        this.showBossBar = plugin.getConfig().getBoolean("show-boss-bar", true);
        this.showBossBarTime = plugin.getConfig().getBoolean("boss-bar-time", true);
        this.bossBarColor = bossColor(plugin.getConfig().getString("boss-bar-color"));
        this.choices = new PlayerBarChoices(new java.io.File(plugin.getDataFolder(), "player-bars.yml"), plugin.getLogger());
    }

    void start() {
        lobby = Bukkit.getWorlds().getFirst();
        prepareLobby();
        lastTickAt = System.currentTimeMillis();
        if (state.pendingReset && state.hasSeason()) {
            resetting = true;
            if (!loadSeasonWorlds()) {
                plugin.getLogger().warning("The attempt that was being reset is missing. A new one will be created.");
            }
            Bukkit.getScheduler().runTask(plugin, this::finishReset);
            return;
        }
        if (state.waiting) {
            if (state.hasSeason() && !loadSeasonWorlds()) {
                plugin.getLogger().warning("The attempt was missing while the lobby was open.");
            }
            for (Player player : Bukkit.getOnlinePlayers()) {
                welcome(player);
                placeInLobby(player);
            }
            updateBar();
            plugin.getLogger().info("Waiting in the lobby.");
            return;
        }
        if (state.hasSeason()) {
            if (!loadSeasonWorlds()) {
                plugin.getLogger().warning("Saved attempt files were missing. Creating a replacement world.");
                createSeason(state.seasonNumber, ThreadLocalRandom.current().nextLong());
            }
        } else {
            createSeason(1, ThreadLocalRandom.current().nextLong());
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            welcome(player);
            sendToPlay(player);
        }
        updateBar();
        plugin.getLogger().info(statusLine());
    }

    void shutdown() {
        saveQuietly();
        for (BossBar personal : bars.values()) {
            personal.removeAll();
        }
        bars.clear();
    }

    void tick() {
        long now = System.currentTimeMillis();
        long delta = now - lastTickAt;
        lastTickAt = now;
        if (!resetting && !state.waiting && overworld != null && someonePlaying()) {
            if (delta < 0 || delta > 60_000) {
                delta = 1000;
            }
            state.playtimeMillis += delta;
            millisSinceSave += delta;
            if (millisSinceSave >= 15_000) {
                millisSinceSave = 0;
                saveQuietly();
            }
        }
        if (state.waiting) {
            ensureLobbyButtons();
            for (Player player : Bukkit.getOnlinePlayers()) {
                if (resetting) {
                    break;
                }
                if (player.getWorld() != lobby || (!operator(player) && player.getGameMode() != GameMode.SPECTATOR)) {
                    placeInLobby(player);
                }
            }
        }
        updateBar();
    }

    void onDeath(PlayerDeathEvent event) {
        Player player = event.getEntity();
        if (resetting || role(player.getWorld()) == null) {
            return;
        }
        event.setKeepInventory(true);
        event.getDrops().clear();
        event.setDroppedExp(0);
        String message = deathText(event, player);
        beginReset(player, message);
    }

    void forceReset(CommandSender sender) {
        if (resetting || saving || overworld == null) {
            tell(sender, "A reset is already running.", NamedTextColor.RED);
            return;
        }
        beginReset(sender instanceof Player player ? player : null, "Forced reset by " + sender.getName());
    }

    void saveWorld(CommandSender sender, String custom) {
        if (resetting) {
            tell(sender, "Wait for the current world change to finish.", NamedTextColor.RED);
            return;
        }
        if (overworld == null) {
            tell(sender, "No attempt is loaded.", NamedTextColor.RED);
            return;
        }
        String stored = "";
        if (custom != null && !custom.isBlank()) {
            try {
                stored = ArchiveStore.cleanName(custom);
            } catch (IOException exception) {
                tell(sender, exception.getMessage(), NamedTextColor.RED);
                return;
            }
        }
        String base = stored.isBlank() ? AttemptNames.folder(state.seasonNumber) : stored;
        String planned;
        try {
            planned = archives.availableName(base);
        } catch (IOException exception) {
            tell(sender, exception.getMessage(), NamedTextColor.RED);
            return;
        }
        state.keepOnReset = true;
        state.keepName = stored;
        try {
            state.save();
        } catch (IOException exception) {
            state.keepOnReset = false;
            state.keepName = "";
            plugin.getLogger().log(Level.SEVERE, "Could not mark the attempt to keep", exception);
            tell(sender, "Could not store that.", NamedTextColor.RED);
            return;
        }
        broadcast(AttemptNames.label(state.seasonNumber) + " will be kept the next time it resets, as " + planned + ".", NamedTextColor.GREEN);
        updateBar();
    }

    void setAttempt(CommandSender sender, int number) {
        if (resetting) {
            tell(sender, "Wait for the current world change to finish.", NamedTextColor.RED);
            return;
        }
        if (number < 1) {
            tell(sender, "The attempt number has to be at least 1.", NamedTextColor.RED);
            return;
        }
        state.seasonNumber = number;
        try {
            state.save();
        } catch (IOException exception) {
            plugin.getLogger().log(Level.SEVERE, "Could not store the attempt number", exception);
            tell(sender, "Could not store that.", NamedTextColor.RED);
            return;
        }
        broadcast("This is now " + AttemptNames.label(number) + ".", NamedTextColor.GREEN);
        updateBar();
    }

    void startFreshAttempt(CommandSender sender, int number) {
        if (resetting || saving) {
            tell(sender, "Wait for the current world change to finish.", NamedTextColor.RED);
            return;
        }
        if (number < 1) {
            tell(sender, "The attempt number has to be at least 1.", NamedTextColor.RED);
            return;
        }
        if (overworld == null) {
            tell(sender, "No attempt is loaded.", NamedTextColor.RED);
            return;
        }
        state.freshNumber = number;
        beginReset(sender instanceof Player player ? player : null, sender.getName() + " started a new world as " + AttemptNames.label(number));
        if (!resetting) {
            state.freshNumber = 0;
            saveQuietly();
        }
    }

    void sendSettings(CommandSender sender) {
        tell(sender, "Settings:", NamedTextColor.GOLD);
        tell(sender, "Boss bar: " + (showBossBar ? "on" : "off"), NamedTextColor.GRAY);
        tell(sender, "Hide it with /hardcore settings bossbar off", NamedTextColor.GRAY);
    }

    void setBossBar(CommandSender sender, boolean shown) {
        showBossBar = shown;
        saveBossSettings();
        updateBar();
        tell(sender, "The default attempt bar is now " + (shown ? "on" : "off") + ". Players can still change it for themselves.", NamedTextColor.GREEN);
    }

    boolean bossBarShownFor(Player player) {
        return wantsBar(player);
    }

    boolean bossBarTimeShownFor(Player player) {
        return wantsTime(player);
    }

    String bossBarPreviewFor(Player player) {
        return barTitle(wantsTime(player));
    }

    void setOwnBossBar(Player player, boolean shown) {
        choices.setBar(player.getUniqueId(), shown);
        updateBar();
        tell(player, shown ? "The attempt bar is on for you." : "The attempt bar is hidden for you.", NamedTextColor.GREEN);
    }

    void setOwnBossBarTime(Player player, boolean shown) {
        choices.setTime(player.getUniqueId(), shown);
        updateBar();
        tell(player, shown ? "The time is on your attempt bar." : "The time is hidden on your attempt bar.", NamedTextColor.GREEN);
    }

    boolean bossBarTimeShown() {
        return showBossBarTime;
    }

    String bossBarColorName() {
        return bossBarColor.name().charAt(0) + bossBarColor.name().substring(1).toLowerCase(Locale.ROOT);
    }

    String bossBarPreview() {
        return barTitle(showBossBarTime);
    }

    void setBossBarTime(CommandSender sender, boolean shown) {
        showBossBarTime = shown;
        saveBossSettings();
        updateBar();
        tell(sender, "The default attempt bar " + (shown ? "shows the time." : "hides the time.") + " Players can still change that for themselves.", NamedTextColor.GREEN);
    }

    void cycleBossBarColor(CommandSender sender) {
        BarColor[] colors = BarColor.values();
        int next = 0;
        for (int index = 0; index < colors.length; index++) {
            if (colors[index] == bossBarColor) {
                next = (index + 1) % colors.length;
                break;
            }
        }
        bossBarColor = colors[next];
        saveBossSettings();
        updateBar();
        tell(sender, "The attempt bar is now " + bossBarColorName().toLowerCase(Locale.ROOT) + ".", NamedTextColor.GREEN);
    }

    private void saveBossSettings() {
        plugin.getConfig().set("show-boss-bar", showBossBar);
        plugin.getConfig().set("boss-bar-time", showBossBarTime);
        plugin.getConfig().set("boss-bar-color", bossBarColor.name());
        plugin.saveConfig();
    }

    private static BarColor bossColor(String name) {
        if (name == null || name.isBlank()) {
            return BarColor.PURPLE;
        }
        try {
            return BarColor.valueOf(name.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            return BarColor.PURPLE;
        }
    }

    private boolean wantsBar(Player player) {
        Boolean choice = choices.bar(player.getUniqueId());
        return choice != null ? choice : showBossBar;
    }

    private boolean wantsTime(Player player) {
        Boolean choice = choices.time(player.getUniqueId());
        return choice != null ? choice : showBossBarTime;
    }

    private String barTitle(boolean includeTime) {
        String title = AttemptNames.label(Math.max(1, state.seasonNumber));
        if (includeTime) {
            title += " · " + ArchiveStore.formatDuration(state.playtimeMillis);
        }
        return title;
    }

    void deleteAllArchives(CommandSender sender) {
        if (resetting || saving) {
            tell(sender, "Wait for the current world change to finish.", NamedTextColor.RED);
            return;
        }
        int count;
        try {
            count = archives.deleteAll();
        } catch (IOException exception) {
            tell(sender, exception.getMessage(), NamedTextColor.RED);
            return;
        }
        tell(sender, "Deleted " + count + " saved world" + (count == 1 ? "" : "s") + ".", NamedTextColor.GREEN);
    }

    boolean waiting() {
        return state.waiting;
    }

    boolean busy() {
        return resetting || saving;
    }

    boolean bossBarShown() {
        return showBossBar;
    }

    String summary() {
        return statusLine();
    }

    boolean isStartButton(org.bukkit.block.Block block) {
        if (startButton == null || block == null || startButton.getWorld() == null) {
            return false;
        }
        return sameBlock(startButton, block);
    }

    boolean isResetButton(org.bukkit.block.Block block) {
        return sameBlock(resetButton, block);
    }

    private static boolean sameBlock(Location location, org.bukkit.block.Block block) {
        if (location == null || block == null || location.getWorld() == null) {
            return false;
        }
        return block.getWorld().equals(location.getWorld())
                && block.getX() == location.getBlockX()
                && block.getY() == location.getBlockY()
                && block.getZ() == location.getBlockZ();
    }

    void nextAttempt(CommandSender sender) {
        if (resetting || saving) {
            tell(sender, "Wait for the current world change to finish.", NamedTextColor.RED);
            return;
        }
        if (overworld == null) {
            startPlaying(sender);
            return;
        }
        advanceToNext = true;
        startAfterClear = true;
        beginClear(deathSaves());
    }

    void startPlaying(CommandSender sender) {
        if (resetting || saving) {
            tell(sender, "Wait for the current world change to finish.", NamedTextColor.RED);
            return;
        }
        if (!state.waiting && overworld != null) {
            tell(sender, "The attempt is already running.", NamedTextColor.GRAY);
            return;
        }
        boolean created = false;
        if (overworld == null || spawn == null) {
            try {
                pausedAt.clear();
                wipeProgress();
                archives.deleteWorlds(foldersFor(Math.max(1, state.seasonNumber)));
                createSeason(Math.max(1, state.seasonNumber), ThreadLocalRandom.current().nextLong());
                created = true;
            } catch (Exception exception) {
                state.waiting = true;
                saveQuietly();
                plugin.getLogger().log(Level.SEVERE, "Could not start a new attempt", exception);
                tell(sender, "The new world could not be created.", NamedTextColor.RED);
                gatherLobby();
                return;
            }
        }
        state.waiting = false;
        saveQuietly();
        for (Player player : Bukkit.getOnlinePlayers()) {
            Location paused = created ? null : pausedAt.remove(player.getUniqueId());
            if (paused != null && paused.getWorld() != null) {
                settle(player, paused);
            } else {
                settle(player, spawn);
            }
        }
        if (created) {
            broadcast(AttemptNames.label(state.seasonNumber) + " is starting. Seed " + state.seed + ".", NamedTextColor.GREEN);
        } else {
            broadcast("Back in " + AttemptNames.label(state.seasonNumber) + ".", NamedTextColor.GREEN);
        }
        updateBar();
    }

    void returnToLobby(CommandSender sender) {
        if (resetting || saving) {
            tell(sender, "Wait for the current world change to finish.", NamedTextColor.RED);
            return;
        }
        state.waiting = true;
        saveQuietly();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (role(player.getWorld()) != null) {
                pausedAt.put(player.getUniqueId(), player.getLocation().clone());
            }
            placeInLobby(player);
        }
        updateBar();
        broadcast(AttemptNames.label(state.seasonNumber) + " is paused. Press Start to return to it.", NamedTextColor.GOLD);
    }

    void resetEverything(CommandSender sender) {
        if (resetting || saving) {
            tell(sender, "Wait for the current world change to finish.", NamedTextColor.RED);
            return;
        }
        advanceToNext = false;
        startAfterClear = false;
        beginClear(state.keepOnReset);
    }

    private void beginClear(boolean archive) {
        state.waiting = true;
        saveQuietly();
        pausedAt.clear();
        gatherLobby();
        if (overworld == null) {
            if (!advanceToNext) {
                blankSeason();
            }
            if (startAfterClear) {
                startAfterClear = false;
                advanceToNext = false;
                startPlaying(Bukkit.getConsoleSender());
            } else {
                broadcast("The lobby is ready. Press Start for " + AttemptNames.label(Math.max(1, state.seasonNumber)) + ".", NamedTextColor.GREEN);
            }
            return;
        }
        archiveOnClear = archive;
        resetting = true;
        lobbyUnloadAttempts = 0;
        Bukkit.getScheduler().runTask(plugin, this::unloadForLobby);
    }

    void welcome(Player player) {
        if (state.waiting) {
            tell(player, "This is the lobby. An operator can press the button to start.", NamedTextColor.GOLD);
            if (overworld != null) {
                tell(player, ruleLine(), fateColor());
            }
            return;
        }
        if (overworld == null) {
            return;
        }
        tell(player, ruleLine(), fateColor());
    }

    void sendToPlay(Player player) {
        if (lobbySafe == null) {
            return;
        }
        if (state.waiting) {
            placeInLobby(player);
            return;
        }
        if (resetting || overworld == null || spawn == null) {
            player.teleport(lobbySafe);
            player.setGameMode(GameMode.SPECTATOR);
            return;
        }
        if (role(player.getWorld()) != null) {
            return;
        }
        settle(player, spawn);
    }

    void adjustRespawn(PlayerRespawnEvent event) {
        if (state.waiting && lobbySafe != null) {
            event.setRespawnLocation(lobbySafe);
            Player player = event.getPlayer();
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (player.isOnline() && state.waiting) {
                    placeInLobby(player);
                }
            });
            return;
        }
        if (resetting || spawn == null) {
            if (lobbySafe != null) {
                event.setRespawnLocation(lobbySafe);
            }
            if (resetting) {
                Player player = event.getPlayer();
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (!player.isOnline() || !resetting) {
                        return;
                    }
                    player.setGameMode(GameMode.SPECTATOR);
                    if (lobbySafe != null) {
                        player.teleport(lobbySafe);
                    }
                    if (resetTitle != null && resetSubtitle != null) {
                        showTitle(resetTitle, resetSubtitle);
                    }
                });
            }
            return;
        }
        World world = event.getRespawnLocation().getWorld();
        if (role(world) == null) {
            event.setRespawnLocation(spawn);
        }
    }

    void reroutePortal(PlayerPortalEvent event) {
        if (resetting || overworld == null || nether == null || end == null) {
            return;
        }
        Dimension from = role(event.getFrom().getWorld());
        if (from == null) {
            return;
        }
        Location fromLocation = event.getFrom();
        Location destination = null;
        PlayerTeleportEvent.TeleportCause cause = event.getCause();
        if (cause == PlayerTeleportEvent.TeleportCause.NETHER_PORTAL) {
            if (from == Dimension.OVERWORLD) {
                destination = safeStand(nether, fromLocation.getX() / 8.0, fromLocation.getY(), fromLocation.getZ() / 8.0, fromLocation.getYaw(), fromLocation.getPitch(), true);
            } else if (from == Dimension.NETHER) {
                destination = safeStand(overworld, fromLocation.getX() * 8.0, fromLocation.getY(), fromLocation.getZ() * 8.0, fromLocation.getYaw(), fromLocation.getPitch(), false);
            }
        } else if (cause == PlayerTeleportEvent.TeleportCause.END_PORTAL) {
            if (from == Dimension.OVERWORLD) {
                destination = endPlatform();
            } else if (from == Dimension.END) {
                destination = spawn == null ? overworld.getSpawnLocation() : spawn;
            }
        }
        if (destination != null) {
            event.setTo(destination);
            event.setSearchRadius(16);
            event.setCanCreatePortal(true);
        }
    }

    void sendStatus(CommandSender sender) {
        tell(sender, statusLine(), NamedTextColor.GOLD);
        tell(sender, ruleLine(), fateColor());
    }

    List<String> archiveNames() throws IOException {
        return archives.list();
    }

    void sendArchives(CommandSender sender) {
        try {
            List<String> names = archives.list();
            if (names.isEmpty()) {
                tell(sender, "No worlds have been saved yet.", NamedTextColor.GRAY);
                return;
            }
            tell(sender, "Saved worlds:", NamedTextColor.GOLD);
            for (String name : names) {
                tell(sender, name, NamedTextColor.GRAY);
            }
        } catch (IOException exception) {
            tell(sender, exception.getMessage(), NamedTextColor.RED);
        }
    }

    void deleteArchive(CommandSender sender, String name) {
        if (resetting || saving) {
            tell(sender, "Wait for the current world change to finish.", NamedTextColor.RED);
            return;
        }
        try {
            archives.deleteArchive(name);
        } catch (IOException exception) {
            tell(sender, exception.getMessage(), NamedTextColor.RED);
            return;
        }
        tell(sender, "Deleted save " + name + ".", NamedTextColor.GREEN);
    }

    void restore(CommandSender sender, String name) {
        if (resetting || saving) {
            tell(sender, "Wait for the current reset to finish.", NamedTextColor.RED);
            return;
        }
        try {
            archives.readMeta(name);
        } catch (IOException exception) {
            tell(sender, exception.getMessage(), NamedTextColor.RED);
            return;
        }
        resetting = true;
        tell(sender, "Putting " + name + " back. The current attempt is replaced and is not saved.", NamedTextColor.GOLD);
        moveEveryoneToLobby();
        Bukkit.getScheduler().runTask(plugin, () -> restoreAfterMove(name));
    }

    private void beginReset(Player cause, String message) {
        if (saving) {
            Bukkit.getScheduler().runTaskLater(plugin, () -> beginReset(cause, message), 10L);
            return;
        }
        if (resetting) {
            return;
        }
        resetting = true;
        unloadAttempts = 0;
        boolean archive = deathSaves();
        state.pendingReset = true;
        state.pendingArchive = archive;
        state.pendingPlayer = cause == null ? "console" : cause.getName();
        state.pendingMessage = message;
        try {
            state.save();
            snapshotPlayersAndWorlds();
        } catch (IOException exception) {
            resetting = false;
            state.pendingReset = false;
            plugin.getLogger().log(Level.SEVERE, "Stopped a reset because the world could not be recorded", exception);
            broadcast("The death was ignored because the world could not be saved to disk.", NamedTextColor.RED);
            return;
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (cause == null || !player.getUniqueId().equals(cause.getUniqueId())) {
                player.setGameMode(GameMode.SPECTATOR);
            }
        }
        String subtitle = archive
                ? "This world has " + ArchiveStore.formatDuration(state.playtimeMillis) + " played, so a copy is being saved."
                : "This world has " + ArchiveStore.formatDuration(state.playtimeMillis) + " played, so it is being deleted.";
        resetTitle = archive ? "World Saved" : "World Wiped";
        resetSubtitle = subtitle;
        showTitle(resetTitle, resetSubtitle);
        if (cause != null) {
            cause.getWorld().setGameRule(GameRule.DO_IMMEDIATE_RESPAWN, true);
            Player dying = cause;
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (dying.isOnline() && dying.isDead()) {
                    dying.spigot().respawn();
                }
                if (resetting && resetTitle != null && resetSubtitle != null) {
                    showTitle(resetTitle, resetSubtitle);
                }
            });
        }
        broadcast(message, NamedTextColor.RED);
        broadcast(subtitle, NamedTextColor.GRAY);
        Bukkit.getScheduler().runTaskLater(plugin, this::finishReset, countdownSeconds * 20L);
    }

    private void finishReset() {
        moveEveryoneToLobby();
        Bukkit.getScheduler().runTask(plugin, this::unloadAndReset);
    }

    private void unloadAndReset() {
        if (seasonWorlds().stream().anyMatch(world -> !world.getPlayers().isEmpty())) {
            moveEveryoneToLobby();
            unloadAttempts++;
            if (unloadAttempts < 10) {
                Bukkit.getScheduler().runTaskLater(plugin, this::unloadAndReset, 10L);
                return;
            }
            recover("Players were still inside the world, so it was left in place.");
            return;
        }
        List<Path> dimensions = dimensionPaths();
        boolean archive = state.pendingArchive;
        boolean fresh = state.freshNumber > 0;
        boolean keep = archive && !continueAfterArchive && !fresh;
        List<Path> freshFolders = fresh ? foldersFor(state.freshNumber) : List.of();
        if (!unloadSeason()) {
            recover("The old world could not be unloaded, so it was left in place.");
            return;
        }
        long playtime = state.playtimeMillis;
        int season = state.seasonNumber;
        long seed = state.seed;
        String player = state.pendingPlayer;
        String message = state.pendingMessage;
        String overKey = state.overworldKey;
        String netherKey = state.netherKey;
        String endKey = state.endKey;
        String keepName = state.keepName;
        List<Path> shared = sharedPaths();
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                Path saved = null;
                if (archive) {
                    String requested = keepName == null || keepName.isBlank() ? AttemptNames.folder(season) : keepName;
                    saved = archives.createArchive(
                            season, playtime, player, message, seed, overKey, netherKey, endKey, dimensions, shared,
                            requested
                    );
                }
                if (!keep) {
                    archives.deleteWorlds(dimensions);
                    archives.deleteWorlds(freshFolders);
                }
                Path archived = saved;
                Bukkit.getScheduler().runTask(plugin, () -> afterResetFiles(archived, keep));
            } catch (Exception exception) {
                plugin.getLogger().log(Level.SEVERE, "Attempt file change failed", exception);
                Bukkit.getScheduler().runTask(plugin, () -> recover(exception.getMessage()));
            }
        });
    }

    private void afterResetFiles(Path archived, boolean keep) {
        if (keep) {
            try {
                archives.restoreStaging();
            } catch (IOException exception) {
                recover(exception.getMessage());
                return;
            }
            if (!loadSeasonWorlds()) {
                recover("The saved world could not be loaded again.");
                return;
            }
            state.pendingReset = false;
            state.keepOnReset = false;
            state.keepName = "";
            saveQuietly();
            resetting = false;
            for (Player player : Bukkit.getOnlinePlayers()) {
                loadSavedPlayer(player);
                revive(player, false);
                if (role(player.getWorld()) == null && spawn != null) {
                    player.teleport(spawn);
                }
            }
            broadcast("Saved this world"
                    + (archived == null ? "." : " as " + archived.getFileName() + ".")
                    + " It is still the world you are playing.", NamedTextColor.GREEN);
            updateBar();
            return;
        }
        try {
            wipeProgress();
            int next = state.freshNumber > 0 ? state.freshNumber : state.seasonNumber + 1;
            createSeason(next, ThreadLocalRandom.current().nextLong());
        } catch (Exception exception) {
            plugin.getLogger().log(Level.SEVERE, "Could not create the next attempt", exception);
            state.pendingReset = true;
            saveQuietly();
            broadcast("The old world is gone, but the new one failed to generate. Restart the server to try again.", NamedTextColor.RED);
            return;
        }
        resetting = false;
        for (Player player : Bukkit.getOnlinePlayers()) {
            revive(player, true);
            sendToPlay(player);
        }
        String saved = archived == null ? "" : " Saved the old one as " + archived.getFileName() + ".";
        broadcast(AttemptNames.label(state.seasonNumber) + " is ready. Seed " + state.seed + "." + saved, NamedTextColor.GREEN);
        showTitle(AttemptNames.label(state.seasonNumber), "Seed " + state.seed);
        updateBar();
    }

    private void restoreAfterMove(String name) {
        List<Path> dimensions = dimensionPaths();
        if (!unloadSeason()) {
            resetting = false;
            broadcast("Could not unload the current world, so nothing was restored.", NamedTextColor.RED);
            return;
        }
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                archives.deleteWorlds(dimensions);
                archives.restoreFiles(name);
                Bukkit.getScheduler().runTask(plugin, () -> finishRestore(name));
            } catch (Exception exception) {
                plugin.getLogger().log(Level.SEVERE, "Restore failed", exception);
                Bukkit.getScheduler().runTask(plugin, () -> recover(exception.getMessage()));
            }
        });
    }

    private void finishRestore(String name) {
        try {
            var meta = archives.readMeta(name);
            state.seasonNumber = meta.getInt("season");
            state.seed = meta.getLong("seed");
            state.playtimeMillis = meta.getLong("playtime-millis");
            state.overworldKey = meta.getString("overworld-key", "");
            state.netherKey = meta.getString("nether-key", "");
            state.endKey = meta.getString("end-key", "");
            state.pendingReset = false;
            if (!loadSeasonWorlds()) {
                throw new IOException("The archived world did not load");
            }
            state.save();
        } catch (Exception exception) {
            recover(exception.getMessage());
            return;
        }
        resetting = false;
        for (Player player : Bukkit.getOnlinePlayers()) {
            loadSavedPlayer(player);
            settle(player, restoredSpot(player));
        }
        broadcast("Restored " + name + ". Seed " + state.seed + ". Playtime " + ArchiveStore.formatDuration(state.playtimeMillis) + ".", NamedTextColor.GREEN);
        updateBar();
    }

    private void recover(String reason) {
        plugin.getLogger().severe(reason);
        loadSeasonWorlds();
        state.pendingReset = false;
        state.freshNumber = 0;
        saveQuietly();
        resetting = false;
        for (Player player : Bukkit.getOnlinePlayers()) {
            settle(player, spawn != null ? spawn : lobbySafe);
        }
        broadcast(reason, NamedTextColor.RED);
        updateBar();
    }

    private void snapshotPlayersAndWorlds() throws IOException {
        for (Player player : Bukkit.getOnlinePlayers()) {
            player.saveData();
        }
        for (World world : seasonWorlds()) {
            world.save();
        }
        archives.stageShared(sharedPaths());
    }

    private void wipeProgress() throws IOException {
        java.util.HashSet<UUID> online = new java.util.HashSet<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            online.add(player.getUniqueId());
            resetProgress(player);
            player.saveData();
        }
        for (Path directory : sharedPaths()) {
            ArchiveStore.deleteOtherPlayers(directory, online);
        }
        ArchiveStore.deleteTree(archivesStaging());
    }

    private Path archivesStaging() {
        return plugin.getDataFolder().toPath().resolve("staging");
    }

    private void createSeason(int number, long seed) {
        String base = "season_" + number;
        NamespacedKey overKey = new NamespacedKey(plugin, base);
        NamespacedKey netherKey = new NamespacedKey(plugin, base + "_nether");
        NamespacedKey endKey = new NamespacedKey(plugin, base + "_the_end");
        World createdOverworld = makeWorld(overKey, World.Environment.NORMAL, seed);
        World createdNether = makeWorld(netherKey, World.Environment.NETHER, seed);
        World createdEnd = makeWorld(endKey, World.Environment.THE_END, seed);
        if (createdOverworld == null || createdNether == null || createdEnd == null) {
            throw new IllegalStateException("Paper did not create one of the attempt worlds");
        }
        overworld = createdOverworld;
        nether = createdNether;
        end = createdEnd;
        prepareSeason(overworld);
        prepareSeason(nether);
        prepareSeason(end);
        spawn = ensureSpawn(overworld);
        state.seasonNumber = number;
        state.overworldKey = overKey.asString();
        state.netherKey = netherKey.asString();
        state.endKey = endKey.asString();
        state.seed = seed;
        state.playtimeMillis = 0;
        state.pendingReset = false;
        state.pendingArchive = false;
        state.keepOnReset = false;
        state.keepName = "";
        state.pendingPlayer = "";
        state.pendingMessage = "";
        state.freshNumber = 0;
        saveQuietly();
        plugin.getLogger().info(AttemptNames.label(number) + " seed " + seed + " at " + overworld.getWorldFolder().getPath());
    }

    private boolean loadSeasonWorlds() {
        overworld = openWorld(state.overworldKey, World.Environment.NORMAL, state.seed);
        nether = openWorld(state.netherKey, World.Environment.NETHER, state.seed);
        end = openWorld(state.endKey, World.Environment.THE_END, state.seed);
        if (overworld == null || nether == null || end == null) {
            return false;
        }
        prepareSeason(overworld);
        prepareSeason(nether);
        prepareSeason(end);
        spawn = overworld.getSpawnLocation();
        return true;
    }

    private World makeWorld(NamespacedKey key, World.Environment environment, long seed) {
        return WorldCreator.ofKey(key)
                .environment(environment)
                .seed(seed)
                .generateStructures(true)
                .hardcore(true)
                .createWorld();
    }

    private World openWorld(String key, World.Environment environment, long seed) {
        NamespacedKey parsed = NamespacedKey.fromString(key);
        if (parsed == null) {
            return null;
        }
        World existing = Bukkit.getWorld(parsed);
        if (existing != null) {
            return existing;
        }
        return WorldCreator.ofKey(parsed)
                .environment(environment)
                .seed(seed)
                .generateStructures(true)
                .hardcore(true)
                .createWorld();
    }

    private boolean unloadSeason() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (role(player.getWorld()) != null) {
                player.teleport(lobbySafe);
                player.setGameMode(GameMode.SPECTATOR);
            }
        }
        boolean unloaded = true;
        for (World world : seasonWorlds()) {
            if (world.getPlayers().isEmpty()) {
                unloaded &= Bukkit.unloadWorld(world, true);
            } else {
                unloaded = false;
            }
        }
        if (unloaded) {
            overworld = null;
            nether = null;
            end = null;
            spawn = null;
        }
        return unloaded;
    }

    private void moveEveryoneToLobby() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.isDead()) {
                player.spigot().respawn();
            }
            player.teleport(lobbySafe);
            player.setGameMode(GameMode.SPECTATOR);
        }
    }

    private void prepareLobby() {
        lobby.setGameRule(GameRule.DO_MOB_SPAWNING, false);
        lobby.setGameRule(GameRule.DO_IMMEDIATE_RESPAWN, true);
        lobby.setStorm(false);
        lobby.setThundering(false);
        lobbySafe = lobbyPlatform();
        lobby.getWorldBorder().setCenter(lobbySafe);
        lobby.getWorldBorder().setSize(48);
        buildLobbyButtons();
    }

    private Location lobbyPlatform() {
        Location origin = lobby.getSpawnLocation();
        int x = origin.getBlockX();
        int z = origin.getBlockZ();
        int y = Math.max(lobby.getMinHeight() + 2, origin.getBlockY());
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                lobby.getBlockAt(x + dx, y - 1, z + dz).setType(Material.BEDROCK);
                lobby.getBlockAt(x + dx, y, z + dz).setType(Material.AIR);
                lobby.getBlockAt(x + dx, y + 1, z + dz).setType(Material.AIR);
            }
        }
        lobby.setSpawnLocation(x, y, z);
        return new Location(lobby, x + 0.5, y, z + 0.5);
    }

    private void buildLobbyButtons() {
        int centerX = lobbySafe.getBlockX();
        int feet = lobbySafe.getBlockY();
        int centerZ = lobbySafe.getBlockZ();
        clearBlock(centerX + 3, feet, centerZ);
        clearBlock(centerX + 3, feet + 1, centerZ);
        clearBlock(centerX + 3, feet + 2, centerZ);
        startButton = new Location(lobby, centerX + 1, feet + 1, centerZ);
        resetButton = new Location(lobby, centerX - 1, feet + 1, centerZ);
        ensureLobbyButtons();
    }

    private void ensureLobbyButtons() {
        if (lobbySafe == null || lobby == null) {
            return;
        }
        int centerX = lobbySafe.getBlockX();
        int feet = lobbySafe.getBlockY();
        int centerZ = lobbySafe.getBlockZ();
        placePillar(centerX + 2, feet, centerZ, org.bukkit.block.BlockFace.WEST, "Start");
        placePillar(centerX - 2, feet, centerZ, org.bukkit.block.BlockFace.EAST, "Next attempt");
    }

    private void placePillar(int stoneX, int feet, int z, org.bukkit.block.BlockFace facing, String label) {
        Block lower = lobby.getBlockAt(stoneX, feet, z);
        Block upper = lobby.getBlockAt(stoneX, feet + 1, z);
        if (lower.getType() != Material.STONE) {
            lower.setType(Material.STONE);
        }
        if (upper.getType() != Material.STONE) {
            upper.setType(Material.STONE);
        }
        int faceX = stoneX + facing.getModX();
        int faceZ = z + facing.getModZ();
        mountButton(lobby.getBlockAt(faceX, feet + 1, faceZ), facing);
        mountSign(lobby.getBlockAt(faceX, feet, faceZ), facing, label);
    }

    private static void mountButton(Block button, org.bukkit.block.BlockFace facing) {
        if (button.getType() == Material.OAK_BUTTON) {
            return;
        }
        button.setType(Material.OAK_BUTTON, false);
        if (button.getBlockData() instanceof org.bukkit.block.data.type.Switch face) {
            face.setFacing(facing);
            face.setAttachedFace(org.bukkit.block.data.FaceAttachable.AttachedFace.WALL);
            button.setBlockData(face);
        }
    }

    private static void mountSign(Block signBlock, org.bukkit.block.BlockFace facing, String label) {
        if (signBlock.getType() != Material.OAK_WALL_SIGN) {
            signBlock.setType(Material.OAK_WALL_SIGN, false);
            if (signBlock.getBlockData() instanceof org.bukkit.block.data.type.WallSign wall) {
                wall.setFacing(facing);
                signBlock.setBlockData(wall, false);
            }
        }
        if (signBlock.getState() instanceof org.bukkit.block.Sign sign) {
            int split = label.indexOf(' ');
            String first = split < 0 ? label : label.substring(0, split);
            String second = split < 0 ? "" : label.substring(split + 1);
            sign.getSide(org.bukkit.block.sign.Side.FRONT).line(0, Component.text(first));
            sign.getSide(org.bukkit.block.sign.Side.FRONT).line(1, Component.text(second));
            sign.setWaxed(true);
            sign.update(true, false);
        }
    }

    private void clearBlock(int x, int y, int z) {
        Block block = lobby.getBlockAt(x, y, z);
        if (block.getType() != Material.AIR && block.getType() != Material.BEDROCK) {
            block.setType(Material.AIR);
        }
    }

    private void gatherLobby() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            placeInLobby(player);
        }
        updateBar();
    }

    private void placeInLobby(Player player) {
        if (!player.isOnline() || lobbySafe == null) {
            return;
        }
        if (player.isDead()) {
            player.spigot().respawn();
        }
        player.leaveVehicle();
        player.setFallDistance(0);
        player.setFlying(false);
        player.teleport(lobbySafe, PlayerTeleportEvent.TeleportCause.PLUGIN);
        boolean op = operator(player);
        player.setGameMode(op ? GameMode.CREATIVE : GameMode.SPECTATOR);
        player.setAllowFlight(op);
        player.setFlying(false);
    }

    private static boolean operator(Player player) {
        return player.isOp() || player.hasPermission("hardcoreseason.admin");
    }

    private void blankSeason() {
        state.seasonNumber = 1;
        state.overworldKey = "";
        state.netherKey = "";
        state.endKey = "";
        state.seed = 0;
        state.playtimeMillis = 0;
        state.pendingReset = false;
        state.pendingArchive = false;
        state.keepOnReset = false;
        state.keepName = "";
        state.pendingPlayer = "";
        state.pendingMessage = "";
        state.freshNumber = 0;
        state.waiting = true;
        saveQuietly();
    }

    private void unloadForLobby() {
        if (seasonWorlds().stream().anyMatch(world -> !world.getPlayers().isEmpty())) {
            gatherLobby();
            lobbyUnloadAttempts++;
            if (lobbyUnloadAttempts < 10) {
                Bukkit.getScheduler().runTaskLater(plugin, this::unloadForLobby, 10L);
                return;
            }
            startAfterClear = false;
            resetting = false;
            broadcast("Players were still inside the world, so it was left in place.", NamedTextColor.RED);
            return;
        }
        List<Path> dimensions = dimensionPaths();
        boolean archive = archiveOnClear;
        if (!unloadSeason()) {
            startAfterClear = false;
            resetting = false;
            gatherLobby();
            broadcast("The world could not be unloaded, so it was left in place.", NamedTextColor.RED);
            return;
        }
        int season = state.seasonNumber;
        long playtime = state.playtimeMillis;
        long seed = state.seed;
        String overKey = state.overworldKey;
        String netherKey = state.netherKey;
        String endKey = state.endKey;
        String keepName = state.keepName;
        List<Path> shared = sharedPaths();
        boolean deleteLive = !archive || advanceToNext;
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                Path saved = null;
                if (archive) {
                    String requested = keepName == null || keepName.isBlank() ? AttemptNames.folder(season) : keepName;
                    saved = archives.createArchive(
                            season, playtime, "lobby", "Reset from the lobby", seed,
                            overKey, netherKey, endKey, dimensions, shared, requested
                    );
                }
                if (deleteLive) {
                    archives.deleteWorlds(dimensions);
                }
                Path archived = saved;
                Bukkit.getScheduler().runTask(plugin, () -> finishLobbyReset(archived));
            } catch (Exception exception) {
                plugin.getLogger().log(Level.SEVERE, "Could not clear the attempt", exception);
                Bukkit.getScheduler().runTask(plugin, () -> {
                    startAfterClear = false;
                    advanceToNext = false;
                    resetting = false;
                    loadSeasonWorlds();
                    gatherLobby();
                    broadcast(exception.getMessage() == null ? "The world could not be cleared." : exception.getMessage(), NamedTextColor.RED);
                });
            }
        });
    }

    private void finishLobbyReset(Path archived) {
        overworld = null;
        nether = null;
        end = null;
        spawn = null;
        resetting = false;
        boolean next = advanceToNext;
        boolean start = startAfterClear;
        advanceToNext = false;
        startAfterClear = false;
        String saved = archived == null ? "" : " Kept the old one as " + archived.getFileName() + ".";
        if (next) {
            int number = Math.max(1, state.seasonNumber) + 1;
            state.seasonNumber = number;
            state.overworldKey = "";
            state.netherKey = "";
            state.endKey = "";
            state.seed = 0;
            state.playtimeMillis = 0;
            state.pendingReset = false;
            state.pendingArchive = false;
            state.keepOnReset = false;
            state.keepName = "";
            state.waiting = true;
            saveQuietly();
            startPlaying(Bukkit.getConsoleSender());
            if (!saved.isBlank()) {
                broadcast(saved.trim(), NamedTextColor.GREEN);
            }
            return;
        }
        blankSeason();
        gatherLobby();
        broadcast("This is Attempt 1 in the lobby." + (saved.isBlank() ? " The old world was deleted." : saved) + " Press Start when you want a new one.", NamedTextColor.GREEN);
    }

    private void prepareSeason(World world) {
        world.setGameRule(GameRule.KEEP_INVENTORY, false);
        world.setGameRule(GameRule.DO_IMMEDIATE_RESPAWN, true);
        world.setGameRule(GameRule.ANNOUNCE_ADVANCEMENTS, true);
    }

    private Location ensureSpawn(World world) {
        Location origin = world.getSpawnLocation();
        int centerX = origin.getBlockX();
        int centerZ = origin.getBlockZ();
        for (int radius = 0; radius <= 48; radius++) {
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (Math.abs(dx) != radius && Math.abs(dz) != radius) {
                        continue;
                    }
                    Location found = standable(world, centerX + dx, centerZ + dz);
                    if (found != null) {
                        world.setSpawnLocation(found.getBlockX(), found.getBlockY(), found.getBlockZ());
                        return found;
                    }
                }
            }
        }
        int y = Math.max(world.getMinHeight() + 1, world.getHighestBlockYAt(centerX, centerZ));
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                world.getBlockAt(centerX + dx, y, centerZ + dz).setType(Material.STONE);
                world.getBlockAt(centerX + dx, y + 1, centerZ + dz).setType(Material.AIR);
                world.getBlockAt(centerX + dx, y + 2, centerZ + dz).setType(Material.AIR);
            }
        }
        world.setSpawnLocation(centerX, y + 1, centerZ);
        return new Location(world, centerX + 0.5, y + 1, centerZ + 0.5);
    }

    private Location standable(World world, int x, int z) {
        int y = world.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES);
        Block ground = world.getBlockAt(x, y, z);
        Material type = ground.getType();
        if (!type.isSolid() || ground.isLiquid() || badFloor(type)) {
            return null;
        }
        if (!world.getBlockAt(x, y + 1, z).isPassable() || !world.getBlockAt(x, y + 2, z).isPassable()) {
            return null;
        }
        return new Location(world, x + 0.5, y + 1, z + 0.5);
    }

    private Location safeStand(World world, double x, double y, double z, float yaw, float pitch, boolean nether) {
        int blockX = (int) Math.floor(x);
        int blockZ = (int) Math.floor(z);
        world.getChunkAt(blockX >> 4, blockZ >> 4);
        int min = Math.max(world.getMinHeight() + 2, 4);
        int max = Math.min(world.getMaxHeight() - 3, nether ? 120 : world.getMaxHeight() - 3);
        int start = (int) Math.max(min, Math.min(max, y));
        for (int distance = 0; distance <= 32; distance++) {
            for (int sign : new int[] {0, 1, -1}) {
                if (distance == 0 && sign != 0) {
                    continue;
                }
                int at = start + sign * distance;
                if (at < min || at > max) {
                    continue;
                }
                Block below = world.getBlockAt(blockX, at - 1, blockZ);
                Block feet = world.getBlockAt(blockX, at, blockZ);
                Block head = world.getBlockAt(blockX, at + 1, blockZ);
                if (below.getType().isSolid() && !below.isLiquid() && !badFloor(below.getType()) && feet.isPassable() && head.isPassable()) {
                    return new Location(world, blockX + 0.5, at, blockZ + 0.5, yaw, pitch);
                }
            }
        }
        int floor = start;
        world.getBlockAt(blockX, floor - 1, blockZ).setType(nether ? Material.NETHERRACK : Material.STONE);
        world.getBlockAt(blockX, floor, blockZ).setType(Material.AIR);
        world.getBlockAt(blockX, floor + 1, blockZ).setType(Material.AIR);
        return new Location(world, blockX + 0.5, floor, blockZ + 0.5, yaw, pitch);
    }

    private Location endPlatform() {
        int x = 100;
        int y = 48;
        int z = 0;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                end.getBlockAt(x + dx, y, z + dz).setType(Material.OBSIDIAN);
                end.getBlockAt(x + dx, y + 1, z + dz).setType(Material.AIR);
                end.getBlockAt(x + dx, y + 2, z + dz).setType(Material.AIR);
            }
        }
        return new Location(end, x + 0.5, y + 1, z + 0.5);
    }

    private void revive(Player player, boolean fresh) {
        if (player.isDead()) {
            player.spigot().respawn();
        }
        player.leaveVehicle();
        player.setGameMode(GameMode.SURVIVAL);
        player.setAllowFlight(false);
        player.setFlying(false);
        player.setFlySpeed(0.1f);
        player.setWalkSpeed(0.2f);
        player.setGliding(false);
        player.setGravity(true);
        player.setFreezeTicks(0);
        player.setInvulnerable(false);
        player.setInvisible(false);
        player.setFallDistance(0);
        player.setFireTicks(0);
        if (fresh) {
            player.setHealth(maxHealth(player));
            player.setFoodLevel(20);
            player.setSaturation(5f);
        } else if (player.getHealth() <= 0) {
            player.setHealth(maxHealth(player));
        }
    }

    private Location restoredSpot(Player player) {
        Location current = player.getLocation();
        World world = current.getWorld();
        if (role(world) != null) {
            return safeStand(world, current.getX(), current.getY(), current.getZ(), current.getYaw(), current.getPitch(), world.getEnvironment() == World.Environment.NETHER);
        }
        return spawn != null ? spawn : lobbySafe;
    }

    private void settle(Player player, Location destination) {
        if (destination == null) {
            return;
        }
        standAndWalk(player, destination);
        Bukkit.getScheduler().runTaskLater(plugin, () -> standAndWalk(player, destination), 20L);
    }

    private void standAndWalk(Player player, Location destination) {
        if (!player.isOnline() || destination.getWorld() == null) {
            return;
        }
        if (player.isDead()) {
            player.spigot().respawn();
        }
        player.leaveVehicle();
        player.setFallDistance(0);
        player.setFireTicks(0);
        player.setFreezeTicks(0);
        player.setVelocity(new Vector(0, 0, 0));
        player.setGliding(false);
        player.setGravity(true);
        player.setInvisible(false);
        player.setInvulnerable(false);
        if (player.getHealth() <= 0) {
            player.setHealth(maxHealth(player));
        }
        player.setGameMode(GameMode.ADVENTURE);
        player.setAllowFlight(false);
        player.setFlying(false);
        player.setFlySpeed(0.1f);
        player.setWalkSpeed(0.2f);
        destination.getWorld().getChunkAt(destination).load();
        player.teleport(destination, PlayerTeleportEvent.TeleportCause.PLUGIN);
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!player.isOnline()) {
                return;
            }
            player.setGameMode(GameMode.SURVIVAL);
            player.setAllowFlight(false);
            player.setFlying(false);
            player.setFlySpeed(0.1f);
            player.setWalkSpeed(0.2f);
            player.setGravity(true);
            player.setVelocity(new Vector(0, 0, 0));
            destination.getWorld().getChunkAt(destination).load();
            player.teleport(destination, PlayerTeleportEvent.TeleportCause.PLUGIN);
        });
    }

    private void resetProgress(Player player) {
        player.getInventory().clear();
        player.getInventory().setArmorContents(null);
        player.getInventory().setItemInOffHand(null);
        player.getEnderChest().clear();
        player.setLevel(0);
        player.setExp(0);
        player.setTotalExperience(0);
        player.setFoodLevel(20);
        player.setSaturation(5f);
        player.setExhaustion(0);
        player.setHealth(maxHealth(player));
        player.setFireTicks(0);
        player.setRemainingAir(player.getMaximumAir());
        player.setRespawnLocation(null, true);
        for (PotionEffect effect : List.copyOf(player.getActivePotionEffects())) {
            player.removePotionEffect(effect.getType());
        }
        Iterator<Advancement> advancements = Bukkit.advancementIterator();
        while (advancements.hasNext()) {
            AdvancementProgress progress = player.getAdvancementProgress(advancements.next());
            for (String criterion : List.copyOf(progress.getAwardedCriteria())) {
                progress.revokeCriteria(criterion);
            }
        }
    }

    private List<Path> dimensionPaths() {
        List<Path> paths = new ArrayList<>();
        for (World world : List.of(overworld, nether, end)) {
            if (world != null) {
                paths.add(world.getWorldFolder().toPath());
                continue;
            }
        }
        if (paths.isEmpty()) {
            paths.addAll(expectedPaths());
        }
        return paths.stream().filter(Files::exists).toList();
    }

    private List<Path> foldersFor(int number) {
        List<Path> paths = new ArrayList<>();
        Path level = ArchiveStore.findLevelRoot(lobby.getWorldFolder().toPath());
        String base = "season_" + number;
        for (String key : List.of(base, base + "_nether", base + "_the_end")) {
            NamespacedKey namespaced = new NamespacedKey(plugin, key);
            Path path = level.resolve("dimensions").resolve(namespaced.getNamespace()).resolve(namespaced.getKey());
            if (Files.exists(path)) {
                paths.add(path);
            }
        }
        return paths;
    }

    private List<Path> expectedPaths() {
        List<Path> paths = new ArrayList<>();
        Path level = ArchiveStore.findLevelRoot(lobby.getWorldFolder().toPath());
        for (String key : List.of(state.overworldKey, state.netherKey, state.endKey)) {
            NamespacedKey parsed = NamespacedKey.fromString(key);
            if (parsed == null) {
                continue;
            }
            Path path = level.resolve("dimensions").resolve(parsed.getNamespace()).resolve(parsed.getKey());
            if (Files.exists(path)) {
                paths.add(path);
            }
        }
        return paths;
    }

    private List<Path> sharedPaths() {
        World anchor = overworld != null ? overworld : lobby;
        return ArchiveStore.sharedDirectories(ArchiveStore.findLevelRoot(anchor.getWorldFolder().toPath()));
    }

    private List<World> seasonWorlds() {
        List<World> worlds = new ArrayList<>();
        if (overworld != null) {
            worlds.add(overworld);
        }
        if (nether != null) {
            worlds.add(nether);
        }
        if (end != null) {
            worlds.add(end);
        }
        return worlds;
    }

    private boolean someonePlaying() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (role(player.getWorld()) != null) {
                return true;
            }
        }
        return false;
    }

    private Dimension role(World world) {
        if (world == null) {
            return null;
        }
        if (world.equals(overworld)) {
            return Dimension.OVERWORLD;
        }
        if (world.equals(nether)) {
            return Dimension.NETHER;
        }
        if (world.equals(end)) {
            return Dimension.END;
        }
        return null;
    }

    private boolean isSeason(World world) {
        return role(world) != null;
    }

    private void updateBar() {
        java.util.Set<UUID> online = new java.util.HashSet<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            online.add(player.getUniqueId());
            boolean show = wantsBar(player) && overworld != null && !resetting && isSeason(player.getWorld());
            BossBar personal = bars.get(player.getUniqueId());
            if (!show) {
                if (personal != null) {
                    personal.removePlayer(player);
                    personal.setVisible(false);
                }
                continue;
            }
            if (personal == null) {
                personal = Bukkit.createBossBar("", bossBarColor, BarStyle.SOLID);
                personal.setProgress(1.0);
                bars.put(player.getUniqueId(), personal);
            }
            personal.setVisible(true);
            personal.setColor(bossBarColor);
            personal.setStyle(BarStyle.SOLID);
            personal.setProgress(1.0);
            personal.setTitle(barTitle(wantsTime(player)));
            if (!personal.getPlayers().contains(player)) {
                personal.addPlayer(player);
            }
        }
        java.util.Iterator<java.util.Map.Entry<UUID, BossBar>> leftover = bars.entrySet().iterator();
        while (leftover.hasNext()) {
            java.util.Map.Entry<UUID, BossBar> entry = leftover.next();
            if (!online.contains(entry.getKey())) {
                entry.getValue().removeAll();
                leftover.remove();
            }
        }
    }

    private String statusLine() {
        if (overworld == null) {
            return "No attempt is loaded.";
        }
        return AttemptNames.label(state.seasonNumber) + ", seed " + state.seed + ", played " + ArchiveStore.formatDuration(state.playtimeMillis) + ".";
    }

    private String ruleLine() {
        String limit = ArchiveStore.formatDuration(thresholdMillis);
        if (deathSaves()) {
            return state.keepOnReset && state.playtimeMillis < thresholdMillis
                    ? "A death saves this world. It was marked to be kept."
                    : "A death saves this world. The cutoff is " + limit + ".";
        }
        return "A death deletes this world until it reaches " + cutoffWords() + ".";
    }

    private String cutoffWords() {
        double hours = plugin.getConfig().getDouble("threshold-hours", 12.0);
        if (hours > 0 && hours == Math.rint(hours)) {
            long whole = Math.round(hours);
            return whole + (whole == 1 ? " hour" : " hours");
        }
        return ArchiveStore.formatDuration(thresholdMillis);
    }

    private boolean deathSaves() {
        return state.keepOnReset || state.playtimeMillis >= thresholdMillis;
    }

    private NamedTextColor fateColor() {
        return deathSaves() ? NamedTextColor.GREEN : NamedTextColor.RED;
    }

    private void showTitle(String title, String subtitle) {
        Title.Times times = Title.Times.times(Duration.ofMillis(200), Duration.ofSeconds(countdownSeconds), Duration.ofMillis(400));
        Title shown = Title.title(Component.text(title, NamedTextColor.GOLD), Component.text(subtitle, NamedTextColor.GRAY), times);
        for (Player player : Bukkit.getOnlinePlayers()) {
            player.showTitle(shown);
        }
    }

    private static double maxHealth(Player player) {
        Attribute health = healthAttribute();
        AttributeInstance attribute = health == null ? null : player.getAttribute(health);
        return attribute == null ? 20.0 : attribute.getValue();
    }

    /** Paper renamed GENERIC_MAX_HEALTH to MAX_HEALTH. Either field is the same attribute. */
    private static Attribute healthAttribute() {
        try {
            return (Attribute) Attribute.class.getField("MAX_HEALTH").get(null);
        } catch (ReflectiveOperationException ignored) {
            try {
                return (Attribute) Attribute.class.getField("GENERIC_MAX_HEALTH").get(null);
            } catch (ReflectiveOperationException alsoIgnored) {
                return null;
            }
        }
    }

    private void broadcast(String message, NamedTextColor color) {
        net.kyori.adventure.text.Component component = Component.text(message, color);
        Bukkit.broadcast(component);
    }

    private void tell(CommandSender sender, String message, NamedTextColor color) {
        sender.sendMessage(Component.text(message, color));
    }

    private void loadSavedPlayer(Player player) {
        try {
            player.loadData();
        } catch (RuntimeException exception) {
            plugin.getLogger().log(Level.WARNING, "Could not load saved player data for " + player.getName(), exception);
        }
    }

    private void saveQuietly() {
        try {
            state.save();
        } catch (IOException exception) {
            plugin.getLogger().log(Level.SEVERE, "Could not save attempt state", exception);
        }
    }

    private static String deathText(PlayerDeathEvent event, Player player) {
        Component component = event.deathMessage();
        if (component == null) {
            return player.getName() + " died";
        }
        String text = PlainTextComponentSerializer.plainText().serialize(component);
        return text.isBlank() ? player.getName() + " died" : text;
    }

    private static boolean badFloor(Material type) {
        return type == Material.CACTUS
                || type == Material.MAGMA_BLOCK
                || type == Material.CAMPFIRE
                || type == Material.SOUL_CAMPFIRE
                || type == Material.POINTED_DRIPSTONE
                || type == Material.SWEET_BERRY_BUSH
                || type == Material.WITHER_ROSE
                || type == Material.POWDER_SNOW
                || type == Material.LAVA
                || type == Material.FIRE
                || type == Material.SOUL_FIRE;
    }
}
