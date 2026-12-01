package dev.toast.hardcoreseason;

import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;

final class SeasonState {
    int seasonNumber;
    String overworldKey = "";
    String netherKey = "";
    String endKey = "";
    long seed;
    long playtimeMillis;
    boolean pendingReset;
    boolean pendingArchive;
    boolean keepOnReset;
    String keepName = "";
    String pendingPlayer = "";
    String pendingMessage = "";
    int freshNumber;
    boolean waiting;

    private final File file;

    private SeasonState(File file) {
        this.file = file;
    }

    static SeasonState load(File file) {
        SeasonState state = new SeasonState(file);
        if (!file.isFile()) {
            return state;
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        state.seasonNumber = yaml.getInt("season");
        state.overworldKey = yaml.getString("overworld-key", "");
        state.netherKey = yaml.getString("nether-key", "");
        state.endKey = yaml.getString("end-key", "");
        state.seed = yaml.getLong("seed");
        state.playtimeMillis = yaml.getLong("playtime-millis");
        state.pendingReset = yaml.getBoolean("pending-reset");
        state.pendingArchive = yaml.getBoolean("pending-archive");
        state.keepOnReset = yaml.getBoolean("keep-on-reset");
        state.keepName = yaml.getString("keep-name", "");
        state.pendingPlayer = yaml.getString("pending-player", "");
        state.pendingMessage = yaml.getString("pending-message", "");
        state.freshNumber = yaml.getInt("fresh-number");
        state.waiting = yaml.getBoolean("waiting");
        return state;
    }

    boolean hasSeason() {
        return seasonNumber > 0 && !overworldKey.isBlank();
    }

    void save() throws IOException {
        File parent = file.getParentFile();
        if (parent != null) {
            parent.mkdirs();
        }
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("season", seasonNumber);
        yaml.set("overworld-key", overworldKey);
        yaml.set("nether-key", netherKey);
        yaml.set("end-key", endKey);
        yaml.set("seed", seed);
        yaml.set("playtime-millis", playtimeMillis);
        yaml.set("pending-reset", pendingReset);
        yaml.set("pending-archive", pendingArchive);
        yaml.set("keep-on-reset", keepOnReset);
        yaml.set("keep-name", keepName);
        yaml.set("pending-player", pendingPlayer);
        yaml.set("pending-message", pendingMessage);
        yaml.set("fresh-number", freshNumber);
        yaml.set("waiting", waiting);
        yaml.save(file);
    }
}
