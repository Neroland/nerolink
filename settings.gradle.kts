pluginManagement {
    repositories {
        // The Neroland convention plugins: a local build first (publishToMavenLocal in neroland-gradle), then
        // GitHub Packages, which needs a token even for public packages: gpr.user / gpr.key, else GITHUB_ACTOR /
        // GITHUB_TOKEN. Without one the repository is left out, so a build that has the plugins locally still works.
        mavenLocal()
        val gprUser = providers.gradleProperty("gpr.user").orElse(providers.environmentVariable("GITHUB_ACTOR")).orNull
        val gprKey = providers.gradleProperty("gpr.key").orElse(providers.environmentVariable("GITHUB_TOKEN")).orNull
        if (gprUser != null && gprKey != null) {
            maven {
                name = "NerolandGradle"
                url = uri("https://maven.pkg.github.com/Neroland/neroland-gradle")
                credentials {
                    username = gprUser
                    password = gprKey
                }
                content { includeGroupByRegex("""za\.co\.neroland(\..+)?""") }
            }
        }
        // The loader mavens come before the plugin portal: under load the portal's plugin-marker lookups fail.
        maven("https://maven.fabricmc.net/")            // Fabric Loom, Loader, API
        maven("https://maven.neoforged.net/releases/")  // NeoForge / NeoForm / ModDevGradle
        maven("https://maven.minecraftforge.net/")      // ForgeGradle / Forge
        maven("https://maven.kikugie.dev/releases")     // Stonecutter
        gradlePluginPortal()
        mavenCentral()
    }
    plugins {
        id("com.gradleup.shadow") version "9.6.1"        // relocated Netty bridge on 1.20.x
    }
}

// The Stonecutter version tree (:<loader>:<mc> for every mc_versions entry; NeoForge from 1.20.2, Forge without
// 1.20.5), foojay, and the plugin versions every node uses all come from za.co.neroland.settings.
plugins {
    id("za.co.neroland.settings") version "0.1.0"
}

rootProject.name = "nerolink"

neroland {
    vcsVersion = "26.2"   // reset point for commits / default checkout
}
