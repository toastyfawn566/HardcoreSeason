# Hardcore Season

A Paper plugin for a shared hardcore world. One death ends the attempt for everyone. If the attempt has less than 12 hours of playtime, the overworld, nether, and end are deleted and a new seed starts. At 12 hours or more, the world is archived first, then a new seed starts. Playtime counts only while somebody is in the attempt.

Players use a normal Paper client. There is no client mod.

## Install

Put `HardcoreSeason.jar` in the server's `plugins` folder and restart. Operators open the menu with `/hardcore`. The first join message tells each player that a death deletes the world until it reaches 12 hours.

`threshold-hours` in `plugins/HardcoreSeason/config.yml` changes that time.

## Build

Java 25 is required for Paper 26.1.2, 26.2, and 26.3. Java 21 is enough for the 1.21 jars.

The jar is written to `build/libs/HardcoreSeason.jar`.

Current version, from `gradle.properties`:

```bash
./gradlew --no-daemon jar
```

Another Paper 26 release:

```bash
./gradlew --no-daemon jar -PminecraftVersion=26.2
```

`26.1.2` and `26.3` work the same way.

Paper 1.21 is published under the older API names, so those builds need three properties. Use Java 21 for them.

```bash
./gradlew --no-daemon jar -PpaperApi=1.21-R0.1-SNAPSHOT -PjavaRelease=21 -PapiVersion=1.21
./gradlew --no-daemon jar -PpaperApi=1.21.1-R0.1-SNAPSHOT -PjavaRelease=21 -PapiVersion=1.21
./gradlew --no-daemon jar -PpaperApi=1.21.4-R0.1-SNAPSHOT -PjavaRelease=21 -PapiVersion=1.21.4
./gradlew --no-daemon jar -PpaperApi=1.21.8-R0.1-SNAPSHOT -PjavaRelease=21 -PapiVersion=1.21.4
./gradlew --no-daemon jar -PpaperApi=1.21.11-R0.1-SNAPSHOT -PjavaRelease=21 -PapiVersion=1.21.4
```

This plugin is played on Paper 26.3. The other builds compile against those Paper APIs.
