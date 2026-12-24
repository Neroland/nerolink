import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import java.io.File
import java.util.concurrent.Callable

// Stonecutter controller: the root project's build script (Stonecutter repoints rootProject.buildFileName here).
// The shared node configuration (Java release per line, repositories, common/ processing and renames, resource
// overlays, legacy datapack rewrites, Eclipse projects, syncModels/genAssets) is za.co.neroland.controller; this
// file holds what NeroLink does differently: the relocated Netty bridge on 1.20.x and the bundled wiki.
plugins {
    id("za.co.neroland.controller")
    id("com.gradleup.shadow") apply false
}

// The version checked out in the IDE / used by a plain `build`. Switch with the generated
// `stonecutterSwitchTo<v>` tasks (or the IDE button). A string LITERAL: Stonecutter rewrites it in place on switch.
stonecutter active "26.4.1"

neroland {
    dependsOnCore = true
    // Fabric on 1.20.x reuses the 1.21.1 access widener.
    fabricLegacyAccessWidener = { mc -> if (mc.startsWith("1.20")) "1.21.1.accesswidener" else "$mc.accesswidener" }
    forgeJarJarMetadataSplit = false
    // NeroLink ships no items, so there are no 1.20.x item models to derive.
    legacyItemModels = false

    // Before 1.21 the bridge's HTTP stack is a relocated Netty bundled in the jar (see below).
    rename("1.21", """\bio\.netty\.""", "za.co.neroland.nerolink.internal.netty.")
}

@Suppress("UNCHECKED_CAST")
fun jsonMap(v: Any?): MutableMap<String, Any?> = v as MutableMap<String, Any?>

subprojects {
    val isNode = parent?.parent != null
    if (!isNode) {
        return@subprojects
    }

    // 1.20.x: Minecraft provides an older Netty for game traffic. Keep the bridge's HTTP stack independent of it by
    // bundling a relocated copy (io.netty -> za.co.neroland.nerolink.internal.netty).
    if (name == "1.20" || name.startsWith("1.20.")) {
        val bridgeNetty = configurations.create("bridgeNetty") {
            isCanBeResolved = true
            isCanBeConsumed = false
        }
        val nettyBridgeVersion = rootProject.property("netty_legacy_bridge_version")
        dependencies.add(bridgeNetty.name, "io.netty:netty-codec-http:$nettyBridgeVersion")
        val nettyJar = tasks.register<ShadowJar>("bridgeNettyJar") {
            archiveBaseName = "nerolink-bridge-netty"
            destinationDirectory = layout.buildDirectory.dir("bridge-netty")
            configurations = listOf(bridgeNetty)
            relocate("io.netty", "za.co.neroland.nerolink.internal.netty")
            exclude("module-info.class", "META-INF/versions/**", "META-INF/*.SF", "META-INF/*.RSA", "META-INF/*.DSA")
            exclude("META-INF/services/reactor.blockhound.integration.BlockHoundIntegration")
            duplicatesStrategy = DuplicatesStrategy.EXCLUDE
        }
        val bridgeJar = nettyJar.flatMap { it.archiveFile }
        dependencies.add("implementation", files(bridgeJar))
        tasks.named<Jar>("jar") {
            dependsOn(nettyJar)
            from(rootProject.file("gradle/licenses/netty-$nettyBridgeVersion.txt")) {
                into("META-INF/licenses")
            }
            from(Callable { zipTree(bridgeJar.get().asFile) }) {
                exclude("META-INF/MANIFEST.MF")
            }
        }
        // Java 17 lines: the mixin configs are written back as compact JSON (the shared rewrite only swaps the
        // compatibility level line by line).
        if (extra["javaRelease"] == 17) {
            tasks.named<ProcessResources>("processResources") {
                val resources = this
                doLast {
                    val mixinName = Regex(""".*\.mixins\.json""")
                    resources.destinationDir.listFiles()?.filter { mixinName.matches(it.name) }?.forEach { mixinFile ->
                        val mixin = jsonMap(JsonSlurper().parse(mixinFile))
                        mixin["compatibilityLevel"] = "JAVA_17"
                        mixinFile.writeText(JsonOutput.toJson(mixin), Charsets.UTF_8)
                    }
                }
            }
        }
    }

    // Bundle NeroLink's OWN wiki into each loader jar for the in-app wiki feature. Single source of truth: the
    // repo-root wiki/*.md (also the published GitHub wiki). The pages land at assets/nerolink/wiki/ with an
    // index.json (slug + title from each page's first "# " heading); CoreModule reads them via WikiPages and serves
    // them under the built-in `core` module's `wiki` section. Kept here rather than the shared wiki bundle because
    // the companion app reads this index's pretty-printed form.
    val wikiSrcDir = rootProject.file("wiki")
    val generateWikiResources = tasks.register<Copy>("generateWikiResources") {
        group = "nerolink"
        description = "Bundle NeroLink's own wiki (wiki/*.md) + a generated index.json into resources."
        from(wikiSrcDir) {
            include("*.md")
            into("assets/nerolink/wiki")
        }
        into(layout.buildDirectory.dir("generated/sources/wiki"))
        doLast {
            val outDir = layout.buildDirectory.dir("generated/sources/wiki/assets/nerolink/wiki").get().asFile
            outDir.mkdirs()
            val pages = mutableListOf<Map<String, String>>()
            val mdFiles = wikiSrcDir.listFiles(java.io.FileFilter { f -> f.isFile && f.name.endsWith(".md") })
            if (mdFiles != null) {
                mdFiles.sortedBy { it.name }.forEach { f ->
                    val slug = f.name.substring(0, f.name.length - 3)
                    var title = slug.replace('-', ' ')
                    f.bufferedReader(Charsets.UTF_8).use { r ->
                        while (true) {
                            val t = (r.readLine() ?: break).trim { it <= ' ' }
                            if (t.startsWith("# ")) { title = t.substring(2).trim { it <= ' ' }; break }
                            if (t.isNotEmpty()) { break }
                        }
                    }
                    pages.add(linkedMapOf("slug" to slug, "title" to title))
                }
            }
            val json = JsonOutput.prettyPrint(JsonOutput.toJson(mapOf("pages" to pages)))
            File(outDir, "index.json").writeText(json, Charsets.UTF_8)
        }
    }
    the<SourceSetContainer>()["main"].resources.srcDir(generateWikiResources)
}
