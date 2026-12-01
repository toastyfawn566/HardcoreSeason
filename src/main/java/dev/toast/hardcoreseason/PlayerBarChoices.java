package dev.toast.hardcoreseason;

import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Per-player boss bar choices. Missing values follow the operator default. */
final class PlayerBarChoices {
    private final File file;
    private final Logger logger;
    private final YamlConfiguration yaml;

    PlayerBarChoices(File file, Logger logger) {
        this.file = file;
        this.logger = logger;
        this.yaml = file.isFile() ? YamlConfiguration.loadConfiguration(file) : new YamlConfiguration();
    }

    Boolean bar(UUID player) {
        String path = player + ".bar";
        return yaml.contains(path) ? yaml.getBoolean(path) : null;
    }

    Boolean time(UUID player) {
        String path = player + ".time";
        return yaml.contains(path) ? yaml.getBoolean(path) : null;
    }

    void setBar(UUID player, boolean shown) {
        yaml.set(player + ".bar", shown);
        save();
    }

    void setTime(UUID player, boolean shown) {
        yaml.set(player + ".time", shown);
        save();
    }

    private void save() {
        try {
            File parent = file.getParentFile();
            if (parent != null) {
                parent.mkdirs();
            }
            yaml.save(file);
        } catch (IOException exception) {
            logger.log(Level.SEVERE, "Could not store a player's boss bar choice", exception);
        }
    }
}
