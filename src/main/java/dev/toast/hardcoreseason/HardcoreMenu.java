package dev.toast.hardcoreseason;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.inventory.AnvilInventory;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.view.AnvilView;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

final class HardcoreMenu implements Listener {
    private enum Kind { MAIN, KEEP, BAR, SAVES, CONFIRM, NAME }

    private final HardcoreSeasonPlugin plugin;
    private final SeasonController seasons;
    private final Map<UUID, String> anvilAction = new ConcurrentHashMap<>();
    private final Map<UUID, String> anvilDraft = new ConcurrentHashMap<>();

    HardcoreMenu(HardcoreSeasonPlugin plugin, SeasonController seasons) {
        this.plugin = plugin;
        this.seasons = seasons;
    }

    void openMain(Player player) {
        MenuHolder holder = new MenuHolder(Kind.MAIN, "", "");
        Inventory inventory = Bukkit.createInventory(holder, 27, Component.text("Hardcore"));
        holder.inventory = inventory;
        inventory.setItem(10, item(Material.EMERALD_BLOCK, "Start", List.of(
                seasons.waiting() ? "Send everyone into the attempt." : "The attempt is already running.",
                "The wooden Start button in the lobby does this too."
        )));
        inventory.setItem(12, item(Material.OAK_DOOR, "Back to the lobby", List.of(
                "Pause this attempt.",
                "Start puts everyone back where they were."
        )));
        inventory.setItem(14, item(Material.GRASS_BLOCK, "Next attempt", List.of(
                "End this attempt and start the next number.",
                "This does not reset the counter.",
                "A world marked to be kept is saved."
        )));
        inventory.setItem(16, item(Material.CLOCK, "Boss bar", List.of(
                seasons.bossBarShown() ? "Showing." : "Hidden.",
                seasons.bossBarPreview()
        )));
        inventory.setItem(20, item(Material.NAME_TAG, "Keep this world", List.of(
                "Choose the default name or type one."
        )));
        inventory.setItem(22, item(Material.CHEST, "Saved worlds", List.of("Restore or delete a saved world.")));
        inventory.setItem(24, item(Material.BEDROCK, "Reset everything", List.of(
                "Go to Attempt 1 in the lobby.",
                "A world marked to be kept is saved instead of deleted."
        )));
        inventory.setItem(4, item(Material.PAPER, "Current attempt", List.of(seasons.summary())));
        player.openInventory(inventory);
    }

    @EventHandler(ignoreCancelled = false)
    public void onPress(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getClickedBlock() == null) {
            return;
        }
        boolean start = seasons.isStartButton(event.getClickedBlock());
        boolean reset = seasons.isResetButton(event.getClickedBlock());
        if (!start && !reset) {
            return;
        }
        event.setCancelled(true);
        Player player = event.getPlayer();
        if (!player.hasPermission("hardcoreseason.admin")) {
            player.sendMessage(Component.text("Only an operator can use that button.", NamedTextColor.RED));
            return;
        }
        player.closeInventory();
        if (reset) {
            seasons.nextAttempt(player);
        } else {
            seasons.startPlaying(player);
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof MenuHolder) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onPrepareAnvil(PrepareAnvilEvent event) {
        if (!(event.getView().getPlayer() instanceof Player player)) {
            return;
        }
        if (!anvilAction.containsKey(player.getUniqueId()) || !(event.getView() instanceof AnvilView anvil)) {
            return;
        }
        String typed = anvil.getRenameText() == null ? "" : anvil.getRenameText().trim();
        anvilDraft.put(player.getUniqueId(), typed);
        anvil.setRepairCost(1);
        anvil.setMaximumRepairCost(40);
        String hint = "Click to keep this world.";
        event.setResult(named(Material.NAME_TAG, typed.isBlank() ? "Use the attempt number" : typed, List.of(hint)));
    }

    @EventHandler
    public void onAnvilClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player) || !(event.getInventory() instanceof AnvilInventory)) {
            return;
        }
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (player.isOnline() && !(player.getOpenInventory().getTopInventory() instanceof AnvilInventory)) {
                anvilAction.remove(player.getUniqueId());
                anvilDraft.remove(player.getUniqueId());
            }
        });
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (anvilAction.containsKey(player.getUniqueId()) && event.getView() instanceof AnvilView) {
            event.setCancelled(true);
            if (event.getRawSlot() != 2) {
                return;
            }
            String typed = renameText(event.getView() instanceof AnvilView anvil ? anvil : null);
            if (typed.isBlank()) {
                typed = anvilDraft.getOrDefault(player.getUniqueId(), "");
            }
            anvilAction.remove(player.getUniqueId());
            anvilDraft.remove(player.getUniqueId());
            String chosen = typed;
            player.closeInventory();
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (!player.isOnline()) {
                    return;
                }
                seasons.saveWorld(player, chosen);
            });
            return;
        }
        if (!(event.getInventory().getHolder() instanceof MenuHolder holder)) {
            return;
        }
        event.setCancelled(true);
        if (event.getClickedInventory() == null || event.getClickedInventory() != event.getView().getTopInventory()) {
            return;
        }
        if (holder.kind == Kind.NAME) {
            return;
        }
        if (event.getCurrentItem() == null || event.getCurrentItem().getType().isAir()) {
            return;
        }
        switch (holder.kind) {
            case MAIN -> clickMain(player, event.getRawSlot());
            case KEEP -> clickKeep(player, event.getRawSlot());
            case BAR -> clickBoss(player, holder, event.getRawSlot());
            case SAVES -> clickSaves(player, event.getRawSlot(), event.getClick(), event.getCurrentItem());
            case CONFIRM -> clickConfirm(player, holder, event.getRawSlot());
            case NAME -> {
            }
        }
    }

    private void clickMain(Player player, int slot) {
        switch (slot) {
            case 10 -> {
                player.closeInventory();
                seasons.startPlaying(player);
            }
            case 12 -> {
                player.closeInventory();
                seasons.returnToLobby(player);
            }
            case 14 -> openConfirm(player, "next", "", "Start the next attempt?", "The counter goes up by one. A world marked to be kept is saved.");
            case 16 -> openBoss(player);
            case 20 -> openKeep(player);
            case 22 -> openSaves(player);
            case 24 -> openConfirm(player, "reset", "", "Reset everything?", "Everyone goes to Attempt 1 in the lobby. A world marked to be kept is saved. Any other world is deleted.");
            default -> {
            }
        }
    }

    private void openKeep(Player player) {
        MenuHolder holder = new MenuHolder(Kind.KEEP, "", "");
        Inventory inventory = Bukkit.createInventory(holder, 27, Component.text("Keep this world"));
        holder.inventory = inventory;
        inventory.setItem(11, item(Material.NAME_TAG, "Default name", List.of("Save it under the attempt number.")));
        inventory.setItem(15, item(Material.WRITABLE_BOOK, "Custom name", List.of("Type a name for the save.")));
        inventory.setItem(22, item(Material.ARROW, "Back", List.of()));
        player.openInventory(inventory);
    }

    private void clickKeep(Player player, int slot) {
        switch (slot) {
            case 11 -> {
                player.closeInventory();
                seasons.saveWorld(player, "");
            }
            case 15 -> openName(player, "save");
            case 22 -> openMain(player);
            default -> {
            }
        }
    }

    void openOwnBoss(Player player) {
        fillBoss(player, true);
    }

    private void openBoss(Player player) {
        fillBoss(player, false);
    }

    private void fillBoss(Player player, boolean own) {
        MenuHolder holder = new MenuHolder(Kind.BAR, own ? "own" : "", "");
        Inventory inventory = Bukkit.createInventory(holder, 27, Component.text(own ? "Your boss bar" : "Boss bar"));
        holder.inventory = inventory;
        boolean shown = own ? seasons.bossBarShownFor(player) : seasons.bossBarShown();
        boolean time = own ? seasons.bossBarTimeShownFor(player) : seasons.bossBarTimeShown();
        String preview = own ? seasons.bossBarPreviewFor(player) : seasons.bossBarPreview();
        inventory.setItem(4, item(Material.PAPER, shown ? "Preview" : "Hidden", List.of(preview)));
        inventory.setItem(10, item(shown ? Material.LIME_DYE : Material.GRAY_DYE, shown ? "Bar: on" : "Bar: off", List.of(
                own ? "Only changes the bar on your screen." : "Click to " + (shown ? "hide" : "show") + " the default bar."
        )));
        if (!own) {
            inventory.setItem(12, item(colorMaterial(seasons.bossBarColorName()), "Color: " + seasons.bossBarColorName(), List.of("Click to change the color.")));
        }
        inventory.setItem(14, item(time ? Material.CLOCK : Material.BARRIER, time ? "Time: on" : "Time: off", List.of(
                own ? "Only changes the time on your screen." : "Click to " + (time ? "hide" : "show") + " the time by default."
        )));
        inventory.setItem(22, item(Material.ARROW, own ? "Close" : "Back", List.of()));
        player.openInventory(inventory);
    }

    private void clickBoss(Player player, MenuHolder holder, int slot) {
        boolean own = "own".equals(holder.action);
        switch (slot) {
            case 10 -> {
                if (own) {
                    seasons.setOwnBossBar(player, !seasons.bossBarShownFor(player));
                } else {
                    seasons.setBossBar(player, !seasons.bossBarShown());
                }
                fillBoss(player, own);
            }
            case 12 -> {
                if (own) {
                    return;
                }
                seasons.cycleBossBarColor(player);
                fillBoss(player, false);
            }
            case 14 -> {
                if (own) {
                    seasons.setOwnBossBarTime(player, !seasons.bossBarTimeShownFor(player));
                } else {
                    seasons.setBossBarTime(player, !seasons.bossBarTimeShown());
                }
                fillBoss(player, own);
            }
            case 22 -> {
                if (own) {
                    player.closeInventory();
                } else {
                    openMain(player);
                }
            }
            default -> {
            }
        }
    }

    private void openSaves(Player player) {
        MenuHolder holder = new MenuHolder(Kind.SAVES, "", "");
        Inventory inventory = Bukkit.createInventory(holder, 54, Component.text("Saved worlds"));
        holder.inventory = inventory;
        List<String> names;
        try {
            names = seasons.archiveNames();
        } catch (IOException exception) {
            player.sendMessage(Component.text(exception.getMessage(), NamedTextColor.RED));
            return;
        }
        int slot = 0;
        for (String name : names) {
            if (slot >= 45) {
                break;
            }
            inventory.setItem(slot++, item(Material.MAP, name, List.of("Left click to restore.", "Right click to delete.")));
        }
        if (names.isEmpty()) {
            inventory.setItem(22, item(Material.PAPER, "No saved worlds", List.of("Kept worlds show up here after a reset.")));
        }
        inventory.setItem(49, item(Material.TNT, "Delete every save", List.of("This does not delete the world you are playing.")));
        inventory.setItem(45, item(Material.ARROW, "Back", List.of()));
        player.openInventory(inventory);
    }

    private void clickSaves(Player player, int slot, ClickType click, ItemStack item) {
        if (slot == 45) {
            openMain(player);
            return;
        }
        if (slot == 49) {
            openConfirm(player, "deleteall", "", "Delete every save?", "Type /hardcore deleteall " + SeasonCommand.DELETE_ALL_PHRASE + " if you would rather do it from chat.");
            return;
        }
        if (slot >= 45 || item.getType() != Material.MAP) {
            return;
        }
        net.kyori.adventure.text.Component custom = item.getItemMeta().displayName();
        if (custom == null) {
            return;
        }
        String name = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(custom);
        if (click.isRightClick()) {
            openConfirm(player, "delete", name, "Delete " + name + "?", "This permanently removes that save.");
        } else {
            openConfirm(player, "restore", name, "Restore " + name + "?", "The current attempt is replaced and is not saved.");
        }
    }

    private void openConfirm(Player player, String action, String target, String title, String detail) {
        MenuHolder holder = new MenuHolder(Kind.CONFIRM, action, target);
        Inventory inventory = Bukkit.createInventory(holder, 27, Component.text("Are you sure?"));
        holder.inventory = inventory;
        inventory.setItem(11, item(Material.LIME_CONCRETE, "Confirm", List.of(title, detail)));
        inventory.setItem(15, item(Material.RED_CONCRETE, "Cancel", List.of("Go back.")));
        player.openInventory(inventory);
    }

    private void clickConfirm(Player player, MenuHolder holder, int slot) {
        if (slot == 15) {
            if (holder.action.equals("delete") || holder.action.equals("restore") || holder.action.equals("deleteall")) {
                openSaves(player);
            } else {
                openMain(player);
            }
            return;
        }
        if (slot != 11) {
            return;
        }
        player.closeInventory();
        switch (holder.action) {
            case "reset" -> seasons.resetEverything(player);
            case "next" -> seasons.nextAttempt(player);
            case "deleteall" -> seasons.deleteAllArchives(player);
            case "delete" -> seasons.deleteArchive(player, holder.target);
            case "restore" -> seasons.restore(player, holder.target);
            default -> {
            }
        }
    }

    private void openName(Player player, String action) {
        anvilAction.put(player.getUniqueId(), action);
        anvilDraft.put(player.getUniqueId(), "");
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!player.isOnline()) {
                anvilAction.remove(player.getUniqueId());
                anvilDraft.remove(player.getUniqueId());
                return;
            }
            MenuHolder holder = new MenuHolder(Kind.NAME, action, "");
            Inventory inventory = Bukkit.createInventory(holder, InventoryType.ANVIL, Component.text("Save name"));
            holder.inventory = inventory;
            inventory.setItem(0, named(Material.PAPER, "", List.of("Type a name, then click the result.")));
            player.openInventory(inventory);
            if (player.getOpenInventory() instanceof AnvilView view) {
                view.setRepairCost(1);
                view.setMaximumRepairCost(40);
            }
        });
    }

    private static String renameText(AnvilView anvil) {
        if (anvil == null || anvil.getRenameText() == null) {
            return "";
        }
        return anvil.getRenameText().trim();
    }

    /** Anvil input. Only the custom name is set, so the text box is what the player types. */
    private static ItemStack named(Material material, String name, List<String> lore) {
        ItemStack stack = new ItemStack(material);
        stack.editMeta(meta -> {
            if (!name.isBlank()) {
                meta.displayName(Component.text(name, NamedTextColor.WHITE));
            }
            if (!lore.isEmpty()) {
                List<Component> lines = new ArrayList<>();
                for (String line : lore) {
                    lines.add(Component.text(line, NamedTextColor.GRAY));
                }
                meta.lore(lines);
            }
        });
        return stack;
    }

    private static Material colorMaterial(String color) {
        return switch (color.toLowerCase(java.util.Locale.ROOT)) {
            case "red" -> Material.RED_DYE;
            case "pink" -> Material.PINK_DYE;
            case "blue" -> Material.BLUE_DYE;
            case "green" -> Material.GREEN_DYE;
            case "yellow" -> Material.YELLOW_DYE;
            case "white" -> Material.WHITE_DYE;
            default -> Material.PURPLE_DYE;
        };
    }

    private static ItemStack item(Material material, String name, List<String> lore) {
        ItemStack stack = new ItemStack(material);
        stack.editMeta(meta -> {
            meta.displayName(Component.text(name, NamedTextColor.WHITE));
            meta.itemName(Component.text(name, NamedTextColor.WHITE));
            if (!lore.isEmpty()) {
                List<Component> lines = new ArrayList<>();
                for (String line : lore) {
                    lines.add(Component.text(line, NamedTextColor.GRAY));
                }
                meta.lore(lines);
            }
        });
        return stack;
    }

    private static final class MenuHolder implements InventoryHolder {
        private final Kind kind;
        private final String action;
        private final String target;
        private Inventory inventory;

        private MenuHolder(Kind kind, String action, String target) {
            this.kind = kind;
            this.action = action;
            this.target = target;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
