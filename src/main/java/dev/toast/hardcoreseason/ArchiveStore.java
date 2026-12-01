package dev.toast.hardcoreseason;

import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.nio.file.FileAlreadyExistsException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

final class ArchiveStore {
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss");

    private final Path serverRoot;
    private final Path archiveRoot;
    private final Path stagingRoot;

    ArchiveStore(Path serverRoot, Path archiveRoot, Path stagingRoot) {
        this.serverRoot = serverRoot.toAbsolutePath().normalize();
        this.archiveRoot = archiveRoot.toAbsolutePath().normalize();
        this.stagingRoot = stagingRoot.toAbsolutePath().normalize();
    }

    Path archiveRoot() {
        return archiveRoot;
    }

    void stageShared(List<Path> sharedDirs) throws IOException {
        deleteTree(stagingRoot);
        Files.createDirectories(stagingRoot);
        for (Path dir : sharedDirs) {
            if (!Files.isDirectory(dir)) {
                continue;
            }
            Path relative = relativeToServer(dir);
            copyTree(dir, stagingRoot.resolve(relative));
        }
    }

    Path createArchive(
            int season,
            long playtimeMillis,
            String player,
            String message,
            long seed,
            String overworldKey,
            String netherKey,
            String endKey,
            List<Path> dimensionDirs,
            List<Path> sharedDirs,
            String folderName
    ) throws IOException {
        Files.createDirectories(archiveRoot);
        Path writing = archiveRoot.resolve(UUID.randomUUID() + ".writing");
        deleteTree(writing);
        Path files = writing.resolve("files");
        Files.createDirectories(files);

        for (Path dir : dimensionDirs) {
            if (!Files.isDirectory(dir)) {
                continue;
            }
            copyTree(dir, files.resolve(relativeToServer(dir)));
        }
        Path stagedShared = stagingRoot;
        if (Files.isDirectory(stagedShared) && !isEmpty(stagedShared)) {
            copyTree(stagedShared, files);
        } else {
            for (Path dir : sharedDirs) {
                if (Files.isDirectory(dir)) {
                    copyTree(dir, files.resolve(relativeToServer(dir)));
                }
            }
        }

        YamlConfiguration meta = new YamlConfiguration();
        meta.set("season", season);
        meta.set("seed", seed);
        meta.set("playtime-millis", playtimeMillis);
        meta.set("playtime", formatDuration(playtimeMillis));
        meta.set("player", player);
        meta.set("message", message);
        meta.set("overworld-key", overworldKey);
        meta.set("nether-key", netherKey);
        meta.set("end-key", endKey);
        meta.set("saved-at", STAMP.format(LocalDateTime.now()));
        meta.save(writing.resolve("season.yml").toFile());
        for (int attempt = 0; attempt < 8; attempt++) {
            String chosen = availableName(folderName);
            Path destination = archiveRoot.resolve(chosen).normalize();
            if (!destination.getParent().equals(archiveRoot)) {
                deleteTree(writing);
                throw new IOException("Archive path escapes the archive directory");
            }
            if (Files.exists(destination)) {
                continue;
            }
            try {
                Files.move(writing, destination);
                return destination;
            } catch (FileAlreadyExistsException ignored) {
                // Another save took this name between the check and the move.
            }
        }
        deleteTree(writing);
        throw new IOException("Could not find a free save name");
    }

    String availableName(String requested) throws IOException {
        String base = cleanName(requested);
        Set<String> taken = takenNames();
        if (!taken.contains(base.toLowerCase(Locale.ROOT))) {
            return base;
        }
        for (int suffix = 1; suffix < 1000; suffix++) {
            String candidate = base + "(" + suffix + ")";
            if (candidate.length() > 48) {
                break;
            }
            if (!taken.contains(candidate.toLowerCase(Locale.ROOT))) {
                return candidate;
            }
        }
        throw new IOException("Too many saves already use the name " + base);
    }

    private Set<String> takenNames() throws IOException {
        Set<String> names = new HashSet<>();
        if (!Files.isDirectory(archiveRoot)) {
            return names;
        }
        try (Stream<Path> stream = Files.list(archiveRoot)) {
            for (Path path : stream.toList()) {
                String name = path.getFileName().toString();
                if (name.endsWith(".writing") || name.endsWith(".previous")) {
                    continue;
                }
                names.add(name.toLowerCase(Locale.ROOT));
            }
        }
        return names;
    }

    static String cleanName(String requested) throws IOException {
        if (requested == null) {
            throw new IOException("Archive name is not valid");
        }
        String name = requested.trim().replaceAll("\\s+", " ");
        if (name.isEmpty() || name.length() > 48 || name.endsWith(".") || name.endsWith(".writing") || name.endsWith(".previous")) {
            throw new IOException("Archive name is not valid");
        }
        if (!name.matches("[A-Za-z0-9][A-Za-z0-9 _().'-]*")) {
            throw new IOException("Use letters, numbers, spaces, and parentheses in the name");
        }
        return name;
    }

    List<String> list() throws IOException {
        if (!Files.isDirectory(archiveRoot)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.list(archiveRoot)) {
            return stream
                    .filter(Files::isDirectory)
                    .filter(path -> {
                        String name = path.getFileName().toString();
                        return !name.endsWith(".writing") && !name.endsWith(".previous");
                    })
                    .filter(path -> Files.isRegularFile(path.resolve("season.yml")))
                    .map(path -> path.getFileName().toString())
                    .sorted()
                    .toList();
        }
    }

    YamlConfiguration readMeta(String name) throws IOException {
        Path archive = resolveArchive(name);
        return YamlConfiguration.loadConfiguration(archive.resolve("season.yml").toFile());
    }

    void restoreFiles(String name) throws IOException {
        Path files = resolveArchive(name).resolve("files");
        if (!Files.isDirectory(files)) {
            throw new IOException("Archive " + name + " has no world files");
        }
        overlay(files);
    }

    void restoreStaging() throws IOException {
        if (Files.isDirectory(stagingRoot)) {
            overlay(stagingRoot);
        }
    }

    private void overlay(Path files) throws IOException {
        try (Stream<Path> walk = Files.walk(files)) {
            List<Path> paths = walk.filter(Files::isRegularFile).toList();
            for (Path source : paths) {
                if (source.getFileName().toString().equals("session.lock")) {
                    continue;
                }
                Path relative = files.relativize(source);
                Path target = serverRoot.resolve(relative).normalize();
                if (!target.startsWith(serverRoot)) {
                    throw new IOException("Archive path escapes the server directory: " + relative);
                }
                Files.createDirectories(target.getParent());
                Files.copy(source, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    void deleteWorlds(List<Path> dimensionDirs) throws IOException {
        for (Path dir : dimensionDirs) {
            Path target = dir.toAbsolutePath().normalize();
            if (!target.startsWith(serverRoot) || target.equals(serverRoot)) {
                throw new IOException("Refusing to delete " + target);
            }
            deleteTree(target);
        }
    }

    Path resolveArchive(String name) throws IOException {
        name = cleanName(name);
        Path archive = archiveRoot.resolve(name).normalize();
        if (!archive.startsWith(archiveRoot) || !Files.isDirectory(archive)) {
            throw new IOException("No archive named " + name);
        }
        return archive;
    }

    void deleteArchive(String name) throws IOException {
        deleteTree(resolveArchive(name));
    }

    int deleteAll() throws IOException {
        int count = 0;
        for (String name : list()) {
            deleteTree(resolveArchive(name));
            count++;
        }
        return count;
    }

    private Path relativeToServer(Path path) {
        Path absolute = path.toAbsolutePath().normalize();
        if (!absolute.startsWith(serverRoot)) {
            throw new IllegalArgumentException("Path is outside the server directory: " + absolute);
        }
        return serverRoot.relativize(absolute);
    }

    private static void copyTree(Path source, Path destination) throws IOException {
        Files.walkFileTree(source, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                Files.createDirectories(destination.resolve(source.relativize(dir)));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                if (file.getFileName().toString().equals("session.lock")) {
                    return FileVisitResult.CONTINUE;
                }
                Path target = destination.resolve(source.relativize(file));
                Files.createDirectories(target.getParent());
                Files.copy(file, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            List<Path> paths = walk.sorted(Comparator.reverseOrder()).toList();
            for (Path path : paths) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static boolean isEmpty(Path dir) throws IOException {
        try (Stream<Path> stream = Files.list(dir)) {
            return stream.findAny().isEmpty();
        }
    }

    static void deleteOtherPlayers(Path directory, java.util.Set<java.util.UUID> keep) throws IOException {
        if (!Files.isDirectory(directory)) {
            return;
        }
        try (Stream<Path> stream = Files.list(directory)) {
            for (Path path : stream.toList()) {
                String name = path.getFileName().toString();
                String id = name;
                if (name.endsWith(".dat")) {
                    id = name.substring(0, name.length() - 4);
                } else if (name.endsWith(".json")) {
                    id = name.substring(0, name.length() - 5);
                }
                try {
                    java.util.UUID uuid = java.util.UUID.fromString(id);
                    if (!keep.contains(uuid)) {
                        Files.deleteIfExists(path);
                    }
                } catch (IllegalArgumentException ignored) {
                    // Leave files that are not player data.
                }
            }
        }
    }

    static List<Path> sharedDirectories(Path levelRoot) {
        List<Path> found = new ArrayList<>();
        for (String name : List.of("players", "playerdata", "stats", "advancements")) {
            Path path = levelRoot.resolve(name);
            if (Files.isDirectory(path)) {
                found.add(path);
            }
        }
        return found;
    }

    static Path findLevelRoot(Path worldFolder) {
        Path path = worldFolder.toAbsolutePath().normalize();
        while (path != null) {
            if (Files.isRegularFile(path.resolve("level.dat"))) {
                return path;
            }
            path = path.getParent();
        }
        return worldFolder.toAbsolutePath().normalize();
    }

    static String formatDuration(long millis) {
        long totalSeconds = Math.max(0, millis) / 1000;
        long hours = totalSeconds / 3600;
        long minutes = (totalSeconds % 3600) / 60;
        long seconds = totalSeconds % 60;
        if (hours > 0) {
            return hours + "h " + minutes + "m";
        }
        if (minutes > 0) {
            return minutes + "m " + seconds + "s";
        }
        return seconds + "s";
    }

}
