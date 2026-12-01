import java.net.URI

plugins {
    java
}

group = "dev.toast"
version = "1.0.0"

val minecraftVersion: String = providers.gradleProperty("minecraftVersion").orElse("26.3").get()
val paperApiOverride: String? = providers.gradleProperty("paperApi").orNull
val javaRelease: Int = providers.gradleProperty("javaRelease").orElse("25").get().toInt()
val apiVersion: String = providers.gradleProperty("apiVersion").orElse("1.21.4").get()

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:${paperApiOverride ?: resolvePaperApi(minecraftVersion)}")
}

tasks.processResources {
    filesMatching("plugin.yml") {
        expand(mapOf(
            "version" to project.version.toString(),
            "apiVersion" to apiVersion
        ))
    }
}

tasks.jar {
    archiveFileName.set("HardcoreSeason.jar")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(javaRelease)
}

fun resolvePaperApi(mc: String): String {
    val cache = file(".paper-api-version")
    val pattern = Regex("<version>(" + Regex.escape(mc) + """\.build\.(\d+)-stable)</version>""")
    try {
        val xml = URI("https://repo.papermc.io/repository/maven-public/io/papermc/paper/paper-api/maven-metadata.xml")
            .toURL()
            .readText()
        val best = pattern.findAll(xml).maxByOrNull { it.groupValues[2].toInt() }?.groupValues?.get(1)
            ?: error("No stable Paper API published for Minecraft $mc")
        cache.writeText(best + "\n")
        logger.lifecycle("Using Paper API $best")
        return best
    } catch (exception: Exception) {
        if (cache.isFile) {
            val cached = cache.readText().trim()
            logger.warn("Could not reach the Paper repo (${exception.message}). Using cached $cached")
            return cached
        }
        throw exception
    }
}
