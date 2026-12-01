package dev.toast.hardcoreseason;

import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.List;
import java.util.Locale;

final class SeasonCommand implements CommandExecutor, TabCompleter {
    static final String DELETE_ALL_PHRASE = "delete-all-saves";

    private final SeasonController seasons;
    private final HardcoreMenu menu;

    SeasonCommand(SeasonController seasons, HardcoreMenu menu) {
        this.seasons = seasons;
        this.menu = menu;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String[] args) {
        if (args.length == 0 || args[0].equalsIgnoreCase("menu")) {
            if (sender instanceof org.bukkit.entity.Player player) {
                if (player.hasPermission("hardcoreseason.admin")) {
                    menu.openMain(player);
                } else {
                    menu.openOwnBoss(player);
                }
                return true;
            }
            seasons.sendStatus(sender);
            return true;
        }
        if (args[0].equalsIgnoreCase("status")) {
            seasons.sendStatus(sender);
            return true;
        }
        if (!sender.hasPermission("hardcoreseason.admin")) {
            sender.sendMessage("Only an operator can do that.");
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "settings" -> {
                if (args.length == 1) {
                    seasons.sendSettings(sender);
                    return true;
                }
                if (args.length == 3 && args[1].equalsIgnoreCase("bossbar")) {
                    if (args[2].equalsIgnoreCase("on")) {
                        seasons.setBossBar(sender, true);
                        return true;
                    }
                    if (args[2].equalsIgnoreCase("off")) {
                        seasons.setBossBar(sender, false);
                        return true;
                    }
                }
                sender.sendMessage("Usage: /hardcore settings");
                sender.sendMessage("Usage: /hardcore settings bossbar on|off");
            }
            case "archives" -> seasons.sendArchives(sender);
            case "save" -> seasons.saveWorld(sender, joinWords(args, 1, args.length));
            case "attempt" -> {
                if (args.length < 2) {
                    sender.sendMessage("Usage: /hardcore attempt <number>");
                    sender.sendMessage("Usage: /hardcore attempt <number> new confirm");
                    sender.sendMessage("Usage: /hardcore attempt reset");
                    return true;
                }
                int nameEnd = args.length;
                boolean fresh = false;
                if (args.length >= 3 && args[args.length - 1].equalsIgnoreCase("confirm") && args[args.length - 2].equalsIgnoreCase("new")) {
                    fresh = true;
                    nameEnd = args.length - 2;
                } else if (args[args.length - 1].equalsIgnoreCase("new")) {
                    sender.sendMessage("That deletes the current world and generates a new seed. Run /hardcore attempt " + joinWords(args, 1, args.length - 1) + " new confirm");
                    return true;
                }
                String token = joinWords(args, 1, nameEnd);
                int number;
                if (token.equalsIgnoreCase("reset")) {
                    number = 1;
                } else {
                    try {
                        number = Integer.parseInt(token);
                    } catch (NumberFormatException exception) {
                        sender.sendMessage("Usage: /hardcore attempt <number>");
                        sender.sendMessage("Usage: /hardcore attempt <number> new confirm");
                        return true;
                    }
                }
                if (fresh) {
                    seasons.startFreshAttempt(sender, number);
                } else {
                    seasons.setAttempt(sender, number);
                }
            }
            case "restore" -> {
                String name = joinWords(args, 1, args.length);
                if (name.isBlank()) {
                    sender.sendMessage("Usage: /hardcore restore <name>");
                    return true;
                }
                seasons.restore(sender, name);
            }
            case "delete" -> {
                String typed = joinWords(args, 1, args.length);
                if (typed.isBlank()) {
                    sender.sendMessage("Usage: /hardcore delete <name> confirm");
                    return true;
                }
                String name = typed;
                boolean confirmed = false;
                if (args.length >= 3 && args[args.length - 1].equalsIgnoreCase("confirm")) {
                    name = joinWords(args, 1, args.length - 1);
                    confirmed = !name.isBlank();
                }
                if (!confirmed) {
                    sender.sendMessage("This permanently removes the save. Run /hardcore delete " + typed + " confirm");
                    return true;
                }
                seasons.deleteArchive(sender, name);
            }
            case "deleteall" -> {
                String typed = joinWords(args, 1, args.length);
                if (!typed.equals(DELETE_ALL_PHRASE)) {
                    sender.sendMessage("This permanently deletes every saved world. Type the whole line exactly:");
                    sender.sendMessage("/hardcore deleteall " + DELETE_ALL_PHRASE);
                    return true;
                }
                seasons.deleteAllArchives(sender);
            }
            case "reset" -> {
                if (args.length < 2 || !args[1].equalsIgnoreCase("confirm")) {
                    sender.sendMessage("This ends the current world. Run /hardcore reset confirm");
                    return true;
                }
                seasons.forceReset(sender);
            }
            default -> sender.sendMessage("Usage: /hardcore [status|settings|save [name]|attempt <number>|archives|restore <name>|delete <name> confirm|reset confirm]");
        }
        return true;
    }

    @Override
    public @Nullable List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command, @NotNull String alias, @NotNull String[] args) {
        if (args.length == 1) {
            List<String> choices = sender.hasPermission("hardcoreseason.admin")
                    ? List.of("menu", "status", "settings", "save", "attempt", "archives", "restore", "delete", "deleteall", "reset")
                    : List.of("menu", "status");
            return choices.stream()
                    .filter(choice -> choice.startsWith(args[0].toLowerCase(Locale.ROOT)))
                    .toList();
        }
        if (args.length >= 2 && (args[0].equalsIgnoreCase("restore") || args[0].equalsIgnoreCase("delete"))
                && sender.hasPermission("hardcoreseason.admin")) {
            try {
                int end = args[0].equalsIgnoreCase("delete") && args[args.length - 1].equalsIgnoreCase("confirm")
                        ? args.length - 1
                        : args.length;
                String prefix = joinWords(args, 1, end).toLowerCase(Locale.ROOT);
                return seasons.archiveNames().stream().filter(name -> name.toLowerCase(Locale.ROOT).startsWith(prefix)).toList();
            } catch (IOException exception) {
                return List.of();
            }
        }
        if (args[0].equalsIgnoreCase("settings") && sender.hasPermission("hardcoreseason.admin")) {
            if (args.length == 2) {
                return List.of("bossbar").stream().filter(choice -> choice.startsWith(args[1].toLowerCase(Locale.ROOT))).toList();
            }
            if (args.length == 3 && args[1].equalsIgnoreCase("bossbar")) {
                return List.of("on", "off").stream().filter(choice -> choice.startsWith(args[2].toLowerCase(Locale.ROOT))).toList();
            }
        }
        if (args[0].equalsIgnoreCase("attempt") && sender.hasPermission("hardcoreseason.admin")) {
            if (args.length == 2) {
                return List.of("reset").stream().filter(choice -> choice.startsWith(args[1].toLowerCase(Locale.ROOT))).toList();
            }
            if (args.length == 3) {
                return List.of("new").stream().filter(choice -> choice.startsWith(args[2].toLowerCase(Locale.ROOT))).toList();
            }
            if (args.length == 4 && args[2].equalsIgnoreCase("new")) {
                return List.of("confirm").stream().filter(choice -> choice.startsWith(args[3].toLowerCase(Locale.ROOT))).toList();
            }
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("reset")) {
            return List.of("confirm");
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("delete")) {
            return List.of("confirm");
        }
        return List.of();
    }

    private static String joinWords(String[] args, int start, int end) {
        if (start >= end) {
            return "";
        }
        return String.join(" ", java.util.Arrays.copyOfRange(args, start, end)).trim();
    }
}
