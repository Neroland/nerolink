import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import dev.kikugie.stonecutter.build.StonecutterBuildExtension
import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import org.gradle.plugins.ide.eclipse.model.Classpath
import org.gradle.plugins.ide.eclipse.model.EclipseModel
import org.gradle.plugins.ide.eclipse.model.SourceFolder
import java.io.File
import java.util.Properties
import java.util.concurrent.Callable
import java.util.regex.Pattern

// =====================================================================
// Stonecutter controller — this IS the root project's build script.
// (Stonecutter repoints rootProject.buildFileName here, so the root
// build config lives in this file.)
//
// Holds: (a) the active version checked out in the IDE, (b) the shared
// config applied to every loader node, (c) the shared-common source roots.
// =====================================================================
plugins {
    id("dev.kikugie.stonecutter")
    id("com.gradleup.shadow") apply false
}

// The version checked out in the IDE / used by a plain `build`. Switch with the
// generated `stonecutterSwitchTo26_1_2` / `...26_2` tasks (or the IDE button).
// A string LITERAL — Stonecutter rewrites it in place on switch.
stonecutter active "26.2"

allprojects {
    group = rootProject.property("mod_group_id")!!
    version = rootProject.property("mod_version")!!
}

// Mechanical renames for Minecraft lines older than the source state (the source is written for 26.x).
// Applied, in order, to the shared common/ Java source of every node whose version is below `below`,
// AFTER Stonecutter's own //? processing. Only for pure renames Mojang made with no behaviour change;
// anything else uses //? if blocks in the source. Loader src/ trees do NOT get these (use //? there).
// `from` is a Java regex and `to` a Java replacement string (`$1` = group 1), exactly as
// String.replaceAll reads them.
data class LegacyRename(val below: String, val from: String, val to: String)

val legacyRenames = listOf(
    // 1.21.11 renamed ResourceLocation -> Identifier and ResourceKey.location() -> identifier().
    LegacyRename("1.21.11", """\bIdentifier\b""", "ResourceLocation"),
    LegacyRename("1.21.11", """\.identifier\(\)""", ".location()"),
    LegacyRename("1.21", """\b((?:net\.minecraft\.resources\.)?ResourceLocation)\s*\.(?:fromNamespaceAndPath|parse|withDefaultNamespace)\(""", "new \$1("),
    LegacyRename("1.21", """\bio\.netty\.""", "za.co.neroland.nerolink.internal.netty."),
    // 26.1 renamed GuiGraphics -> GuiGraphicsExtractor and its drawString(..) -> text(..). The text()
    // rename is keyed on the receiver names this codebase uses for the graphics object (g / graphics).
    LegacyRename("26.1", """\bGuiGraphicsExtractor\b""", "GuiGraphics"),
    // 1.21.1-1.21.4 have no SavedDataType and an abstract NBT SavedData.save(..). Core ships look-alikes
    // in data.compat; stores are declared through data.SavedDataCompat, so only these two lines differ.
    LegacyRename("1.21.5", """import net\.minecraft\.world\.level\.saveddata\.SavedDataType;""",
            "import za.co.neroland.nerolandcore.data.compat.SavedDataType;"),
    LegacyRename("1.21.5", """(\bclass\s+\w+\s+)extends\s+SavedData\b""",
            "\$1extends za.co.neroland.nerolandcore.data.compat.CodecSavedData"),
    LegacyRename("26.1", """\b(g|graphics|guiGraphics)\.text\(""", "\$1.drawString("),
    // 1.21.2 renamed Registry.get(ResourceLocation|ResourceKey) -> getValue(..) (same arguments, same result).
    // Keyed on BuiltInRegistries receivers so Map.Entry/BlockState getValue(..) calls are left alone.
    LegacyRename("1.21.2", """\b(BuiltInRegistries\.[A-Z_]+)\.getValue\(""", "\$1.get("),
    // 1.21.1-1.21.5 have no ValueInput/ValueOutput (block entities load/save a CompoundTag + registry
    // lookup). Core ships look-alikes in data.compat; the save/load overrides themselves are //? blocks.
    LegacyRename("1.21.6", """import net\.minecraft\.world\.level\.storage\.ValueInput;""",
            "import za.co.neroland.nerolandcore.data.compat.ValueInput;"),
    LegacyRename("1.21.6", """import net\.minecraft\.world\.level\.storage\.ValueOutput;""",
            "import za.co.neroland.nerolandcore.data.compat.ValueOutput;"),
    // Loader APIs renamed for 26.1: Fabric Transfer's ContainerStorage was InventoryStorage, the payload
    // registries were playS2C/playC2S; Forge's ModList was an instance (ModList.get()).
    LegacyRename("26.1", """\bContainerStorage\b""", "InventoryStorage"),
    LegacyRename("26.1", """PayloadTypeRegistry\.clientboundPlay\(\)""", "PayloadTypeRegistry.playS2C()"),
    LegacyRename("26.1", """PayloadTypeRegistry\.serverboundPlay\(\)""", "PayloadTypeRegistry.playC2S()"),
    LegacyRename("26.1", """\bModList\.(getMods|isLoaded|getModContainerById)\(""", "ModList.get().\$1("),
)

fun applyRenames(text: String, renames: List<LegacyRename>): String =
    renames.fold(text) { t, r -> Pattern.compile(r.from).matcher(t).replaceAll(r.to) }

fun renamesKey(renames: List<LegacyRename>): String = renames.joinToString("|") { "${it.from}->${it.to}" }

fun relPath(root: File, f: File): String = root.toPath().relativize(f.toPath()).toString().replace('\\', '/')

@Suppress("UNCHECKED_CAST")
fun jsonMap(v: Any?): MutableMap<String, Any?> = v as MutableMap<String, Any?>

// Shared common source — pulled into every loader node (single copy -> no drift).
// Dynamic, machine-independent paths (resolved from rootProject.projectDir). The loader scripts read
// them as rootProject.extra["commonJava"] / rootProject.extra["commonResources"].
val commonJava = "${rootProject.projectDir}/common/src/main/java"
val commonResources = "${rootProject.projectDir}/common/src/main/resources"
extra["commonJava"] = commonJava
extra["commonResources"] = commonResources

subprojects {
    apply(plugin = "java")
    val sourceSets = the<SourceSetContainer>()

    // Minecraft 1.21.x runs on Java 21, so its cells must emit Java 21 bytecode (and may not use
    // Java 22+ language features). 26.x cells stay on Java 25. A node's project name IS its MC version.
    val javaRelease = if (name in listOf("1.20", "1.20.1", "1.20.2", "1.20.3", "1.20.4"))
        17 else (if (name.startsWith("1.")) 21 else 25)
    extra["javaRelease"] = javaRelease

    configure<JavaPluginExtension> {
        toolchain.languageVersion = JavaLanguageVersion.of(javaRelease)
    }

    tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
        options.release = javaRelease
    }

    repositories {
        mavenLocal() // Neroland Core (nerolandcore-<loader>-<mc>) published locally; see USING-CORE.md
        // Neroland Core from GitHub Packages — resolves in CI and on fresh clones, where mavenLocal is
        // empty. mavenLocal() above still wins for local devs who run Core's publishToMavenLocal.
        // Auth: gradle props gpr.user/gpr.key, else env GITHUB_ACTOR/GITHUB_TOKEN. Lazy getOrNull() so a
        // local build that resolves Core from mavenLocal never needs a token. See USING-CORE.md.
        maven {
            name = "NerolandCoreGitHubPackages"
            url = uri("https://maven.pkg.github.com/Neroland/neroland-core")
            credentials {
                username = providers.gradleProperty("gpr.user").orElse(providers.environmentVariable("GITHUB_ACTOR")).orNull
                password = providers.gradleProperty("gpr.key").orElse(providers.environmentVariable("GITHUB_TOKEN")).orNull
            }
            content { includeGroup("za.co.neroland.nerolandcore") }
        }
        mavenCentral()
        maven("https://maven.fabricmc.net/")
        maven("https://maven.neoforged.net/releases/")
        maven("https://maven.minecraftforge.net/")
        maven { name = "BlameJared"; url = uri("https://maven.blamejared.com/") } // JEI
        // CurseMaven — EMI Unofficial Port (optional EMI compat). Restricted to its group so nothing else resolves here.
        maven {
            name = "CurseMaven"
            url = uri("https://cursemaven.com")
            content { includeGroup("curse.maven") }
        }
    }

    // Generate static Eclipse projects (.project/.classpath) ONLY for the version
    // NODES (:fabric:26.1.2, :neoforge:26.2, :forge:26.2, ...), NOT the branch-parent containers
    // (:fabric / :neoforge / :forge) or root. A node lives INSIDE its branch dir
    // (fabric/versions/26.2); if the branch parent ALSO carried a .project, the redhat
    // Java extension would reject the nested node ("not a valid java project"). Keeping
    // branch parents as plain folders lets VS Code import each node as a standalone project.
    val isNode = parent?.parent != null
    val legacyPackFormats = mapOf(
            "1.20" to listOf(15, 15), "1.20.1" to listOf(15, 15), "1.20.2" to listOf(18, 18),
            "1.20.3" to listOf(22, 26), "1.20.4" to listOf(22, 26), "1.20.5" to listOf(32, 41), "1.20.6" to listOf(32, 41)
    )[name]
    if (isNode && legacyPackFormats != null) {
        // Older Minecraft provides Netty for game traffic. Keep the bridge's HTTP stack independent of it.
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
        tasks.named<ProcessResources>("processResources") {
            val resources = this
            doLast {
                val packFile = File(resources.destinationDir, "pack.mcmeta")
                val pack = jsonMap(JsonSlurper().parse(packFile))
                val packSection = jsonMap(pack["pack"])
                packSection.putAll(linkedMapOf("pack_format" to legacyPackFormats[0], "supported_formats" to legacyPackFormats))
                packSection.remove("min_format")
                packSection.remove("max_format")
                packFile.writeText(JsonOutput.toJson(pack), Charsets.UTF_8)
                if (javaRelease == 17) {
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

    // Stonecutter only preprocesses a node's own src/ tree; the shared common/ source above is spliced
    // in raw, so it could never carry `//? if >=26.3 {` blocks. Route it through Stonecutter's public
    // process() API for every NON-active node (output under build/generated/stonecutter-common/java).
    // The active node keeps the raw folder, so the IDE still edits the real files. Keep common/ in the
    // vcsVersion state, exactly like the loader src/ trees.
    if (isNode) {
        afterEvaluate {
            val node = this
            val sc = node.extensions.findByName("stonecutter") as StonecutterBuildExtension?
            if (sc == null || sc.current.isActive) {
                return@afterEvaluate
            }
            val raw = File(commonJava).canonicalFile
            val outRel = "build/generated/stonecutter-common/java"
            val outDir = node.file(outRel)
            // Mechanical renames that apply to this node (see legacyRenames above), in order.
            val renames = legacyRenames.filter { sc.eval(sc.current.version, "<" + it.below) }
            // Preprocess one shared source tree (//? blocks + mechanical renames) into a node-local copy.
            val processTree = { srcRoot: File, dstRel: String ->
                val dstRoot = node.file(dstRel)
                node.delete(dstRoot)
                srcRoot.walkTopDown().filter { it.isFile }.forEach { f ->
                    val rel = relPath(srcRoot, f)
                    val dst = File(dstRoot, rel)
                    if (f.name.endsWith(".java") && f.readText(Charsets.UTF_8).contains("//?")) {
                        sc.process(f, "$dstRel/$rel")
                    } else {
                        dst.parentFile.mkdirs()
                        dst.writeBytes(f.readBytes())
                    }
                    if (f.name.endsWith(".java") && renames.isNotEmpty()) {
                        dst.writeText(applyRenames(dst.readText(Charsets.UTF_8), renames), Charsets.UTF_8)
                    }
                }
            }
            val processCommon = node.tasks.register("stonecutterProcessCommon") {
                group = "stonecutter"
                description = "Preprocesses the shared common/ Java source for this Minecraft version."
                inputs.dir(raw)
                inputs.property("mc", sc.current.version)
                inputs.property("renames", renamesKey(renames))
                outputs.dir(outDir)
                doLast {
                    processTree(raw, outRel)
                }
            }
            // The loader src/ trees are preprocessed by Stonecutter's own stonecutterGenerate task; apply the same
            // mechanical renames to its output so loader code follows the same rules as common/.
            val scGen = node.tasks.findByName("stonecutterGenerate")
            if (scGen != null && renames.isNotEmpty()) {
                scGen.inputs.property("legacyRenames", renamesKey(renames))
                scGen.doLast {
                    scGen.outputs.files.forEach { root ->
                        if (!root.exists()) {
                            return@forEach
                        }
                        root.walkTopDown().filter { it.isFile && it.name.endsWith(".java") }.forEach { f ->
                            val text = f.readText(Charsets.UTF_8)
                            val out = applyRenames(text, renames)
                            if (out != text) {
                                f.writeText(out, Charsets.UTF_8)
                            }
                        }
                    }
                }
            }
            // Re-setting srcDirs resolves every entry to a plain File, which would drop Stonecutter's own
            // task dependency on its generated sources, so re-attach it to the untouched entries.
            val nodeSourceSets = node.the<SourceSetContainer>()
            val scGenerate = node.tasks.findByName("stonecutterGenerate")
            val javaSrc = nodeSourceSets["main"].java
            javaSrc.setSrcDirs(javaSrc.srcDirs.map {
                if (it.canonicalFile == raw) {
                    node.files(outDir).builtBy(processCommon)
                } else if (scGenerate != null) {
                    node.files(it).builtBy(scGenerate)
                } else {
                    it
                }
            })
            // The shared unit tests (common/src/test/java, wired into a node's test source set by its loader
            // build script) are written against the same 26.x source state, so they get the same treatment.
            val rawTest = File("${rootProject.projectDir}/common/src/test/java").canonicalFile
            val testSet = nodeSourceSets.findByName("test")
            if (testSet != null && rawTest.isDirectory && testSet.java.srcDirs.any { it.canonicalFile == rawTest }) {
                val testOutRel = "build/generated/stonecutter-common/test-java"
                val processCommonTest = node.tasks.register("stonecutterProcessCommonTest") {
                    group = "stonecutter"
                    description = "Preprocesses the shared common/ unit-test source for this Minecraft version."
                    inputs.dir(rawTest)
                    inputs.property("mc", sc.current.version)
                    inputs.property("renames", renamesKey(renames))
                    outputs.dir(node.file(testOutRel))
                    doLast {
                        processTree(rawTest, testOutRel)
                    }
                }
                // As for main: keep Stonecutter's own generated test dir wired to the task that produces it.
                val scGenerateTest = node.tasks.findByName("stonecutterGenerateTest")
                testSet.java.setSrcDirs(testSet.java.srcDirs.map {
                    if (it.canonicalFile == rawTest) {
                        node.files(node.file(testOutRel)).builtBy(processCommonTest)
                    } else if (scGenerateTest != null) {
                        node.files(it).builtBy(scGenerateTest)
                    } else {
                        it
                    }
                })
            }
        }
    }

    // Version-specific resource overlays: common/src/main/resources-<mc> is merged OVER the shared
    // common/src/main/resources for every node whose Minecraft version is >= <mc> (later overlays win).
    // Needed where a datapack file's format differs between versions (e.g. 26.3's worldgen/feature).
    if (isNode) {
        afterEvaluate {
            val node = this
            val sc = node.extensions.findByName("stonecutter") as StonecutterBuildExtension?
                    ?: return@afterEvaluate
            val base = File(commonResources).canonicalFile
            val verOf = { d: File -> d.name.substring("resources-".length) }
            val overlays = (base.parentFile.listFiles() ?: emptyArray()).filter {
                it.isDirectory && it.name.startsWith("resources-") && sc.eval(sc.current.version, ">=" + verOf(it))
            }.sortedWith { a, b ->
                val x = verOf(a).split('.').filter { it.isNotEmpty() }.map { it.toInt() }
                val y = verOf(b).split('.').filter { it.isNotEmpty() }.map { it.toInt() }
                val n = maxOf(x.size, y.size)
                var result = 0
                for (i in 0 until n) {
                    val c = (if (i < x.size) x[i] else 0).compareTo(if (i < y.size) y[i] else 0)
                    if (c != 0) {
                        result = c
                        break
                    }
                }
                result
            }
            if (overlays.isEmpty()) {
                return@afterEvaluate
            }
            // Stage ONLY the overlays, and ADD that directory as an extra resource srcDir — never
            // rebuild sourceSets.main.resources.srcDirs. Reading srcDirs resolves every entry to a
            // plain File and discards the task that produces it; re-adding them with a blanket
            // builtBy(stonecutterGenerate) silently replaced generateModMetadata as the producer of
            // the generated manifest, so processResources stopped running it and the jar shipped
            // with no fabric.mod.json / mods.toml. Incremental builds hid it (a manifest from an
            // earlier run was still on disk); clean builds failed.
            val outDir = node.file("build/generated/stonecutter-common/resources")
            val mergeResources = node.tasks.register<Sync>("mergeCommonResources") {
                group = "stonecutter"
                description = "Stages the version-specific common/src/main/resources-<mc> overlays."
                duplicatesStrategy = DuplicatesStrategy.INCLUDE // later overlays win over earlier ones
                overlays.forEach { from(it) }
                into(outDir)
            }
            // Appended last, so on a duplicate path the overlay wins over the shared common resources.
            node.the<SourceSetContainer>()["main"].resources.srcDir(node.files(outDir).builtBy(mergeResources))
            node.tasks.named<ProcessResources>("processResources") {
                duplicatesStrategy = DuplicatesStrategy.INCLUDE
            }
        }
    }
    // Recipe ingredients: 1.21.2 made a bare item id / "#tag" string a valid ingredient, and the source
    // recipes use that short form. For older nodes, rewrite every data/*/recipe/*.json to the
    // {"item": ..} / {"tag": ..} object form at build time (same files, overlaid last so they win), instead
    // of keeping a second hand-written copy of each recipe.
    if (isNode) {
        afterEvaluate {
            val node = this
            val sc = node.extensions.findByName("stonecutter") as StonecutterBuildExtension?
            if (sc == null || !sc.eval(sc.current.version, "<1.21.2")) {
                return@afterEvaluate
            }
            val base = File(commonResources).canonicalFile
            val outDir = node.file("build/generated/legacy-recipes")
            val legacyRecipes = node.tasks.register("legacyRecipes") {
                group = "stonecutter"
                description = "Rewrites short-form recipe ingredients to the pre-1.21.2 object form."
                inputs.dir(base)
                outputs.dir(outDir)
                doLast {
                    node.delete(outDir)
                    val slurper = JsonSlurper()
                    fun conv(v: Any?): Any? {
                        if (v is String) {
                            return if (v.startsWith("#")) linkedMapOf("tag" to v.substring(1)) else linkedMapOf("item" to v)
                        }
                        return if (v is List<*>) v.map { conv(it) } else v
                    }
                    val recipePath = Regex("""data/[^/]+/recipe/.+\.json""")
                    base.walkTopDown().filter { it.isFile }.forEach { f ->
                        val rel = relPath(base, f)
                        if (!recipePath.matches(rel)) {
                            return@forEach
                        }
                        val json = jsonMap(slurper.parse(f))
                        val key = json["key"]
                        if (key is Map<*, *>) {
                            json["key"] = jsonMap(key).mapValuesTo(LinkedHashMap()) { conv(it.value) }
                        }
                        val ingredients = json["ingredients"]
                        if (ingredients is List<*>) {
                            json["ingredients"] = ingredients.map { conv(it) }
                        }
                        listOf("ingredient", "template", "base", "addition").forEach { k ->
                            if (json[k] != null) {
                                json[k] = conv(json[k])
                            }
                        }
                        val dst = File(outDir, rel)
                        dst.parentFile.mkdirs()
                        dst.writeText(JsonOutput.prettyPrint(JsonOutput.toJson(json)), Charsets.UTF_8)
                    }
                }
            }
            node.the<SourceSetContainer>()["main"].resources.srcDir(node.files(outDir).builtBy(legacyRecipes))
            node.tasks.named<ProcessResources>("processResources") {
                duplicatesStrategy = DuplicatesStrategy.INCLUDE
            }
        }
    }
    if (isNode) {
        // Compute the unique name HERE (project = the Gradle project); inside the eclipse model block
        // `project` means the Eclipse model, which has no `parent`.
        val nodeEclipseName = "nerolink-${parent!!.name}-$name"
        apply(plugin = "eclipse")
        configure<EclipseModel> {
            project {
                // Multiple nodes share the leaf name ('26.1.2' under fabric/neoforge/forge);
                // give each a unique Eclipse project name.
                name = nodeEclipseName
                // Strip Loom's Buildship nature so VS Code imports the static .classpath
                // instead of attempting a live (failing) Gradle import.
                file {
                    whenMerged(Action<org.gradle.plugins.ide.eclipse.model.Project> {
                        natures.removeAll { it.startsWith("org.eclipse.buildship") }
                        buildCommands.removeAll { it.name.startsWith("org.eclipse.buildship") }
                    })
                }
            }
            // SINGLE SOURCE OF TRUTH: merge tools/ecj.prefs into this node's generated
            // .settings/org.eclipse.jdt.core.prefs so the VS Code Java language server applies the
            // EXACT same compiler-problem severities (and disabled null analysis) as the `ecjCheck`
            // Gradle task. Edit tools/ecj.prefs, re-run `./gradlew eclipse`, reload VS Code.
            jdt {
                file {
                    withProperties {
                        val props = this
                        val prefsFile = rootProject.file("tools/ecj.prefs")
                        if (prefsFile.exists()) {
                            val loaded = Properties()
                            prefsFile.inputStream().use { loaded.load(it) }
                            loaded.stringPropertyNames().forEach { k ->
                                props.setProperty(k, loaded.getProperty(k))
                            }
                        }
                    }
                }
            }
            // De-duplicate source-folder classpath entries. Loom/ModDevGradle + the `eclipse` plugin
            // can emit the SAME generated source dir twice (e.g. build/generated/sources/modMetadata
            // and build/generated/stonecutter/main/resources — once as a real entry, once with
            // excluding="**"), which Eclipse/VS Code rejects as "Build path contains duplicate entry"
            // and refuses to build. Keep one entry per path, preferring the non-excluded (real) one.
            classpath {
                file {
                    whenMerged(Action<Classpath> {
                        val byPath = LinkedHashMap<String, org.gradle.plugins.ide.eclipse.model.ClasspathEntry>()
                        val excludesOf = { e: Any -> if (e is SourceFolder) e.excludes else emptySet<String>() }
                        val pathOf = { e: Any -> (e as org.gradle.plugins.ide.eclipse.model.AbstractClasspathEntry).path }
                        entries.forEach { e ->
                            if (e.kind == "src") {
                                val prev = byPath[pathOf(e)]
                                if (prev == null) {
                                    byPath[pathOf(e)] = e
                                } else {
                                    val prevAll = excludesOf(prev).contains("**")
                                    val curAll = excludesOf(e).contains("**")
                                    if (prevAll && !curAll) {
                                        byPath[pathOf(e)] = e
                                    }
                                }
                            }
                        }
                        val keep = byPath.values.toSet()
                        entries.removeAll { it.kind == "src" && it !in keep }
                    })
                }
            }
        }
    }

    // -----------------------------------------------------------------------
    // Bundle NeroLink's OWN wiki into each loader jar for the in-app wiki feature.
    // Single source of truth: the repo-root wiki/*.md (also the published GitHub wiki).
    // This copies those pages into processed resources at assets/nerolink/wiki/ and writes
    // a generated index.json (slug + title list) alongside them, because classpath directory
    // listing is unreliable across loaders/jars. CoreModule reads them via WikiPages and serves
    // them under the built-in `core` module's `wiki` section. Wired into resources exactly like
    // generateModMetadata, so processResources -> the jar picks it up. Node-only (no branch
    // containers / root), matching the eclipse block above.
    if (isNode) {
        val wikiSrcDir = rootProject.file("wiki")
        val generateWikiResources = tasks.register<Copy>("generateWikiResources") {
            group = "nerolink"
            description = "Bundle NeroLink's own wiki (wiki/*.md) + a generated index.json into resources."
            from(wikiSrcDir) {
                include("*.md")
                into("assets/nerolink/wiki")
            }
            into(layout.buildDirectory.dir("generated/sources/wiki"))
            // The `from` spec above already tracks the wiki/*.md set as task inputs, so the copy
            // (and the index.json regenerated in doLast) re-runs whenever a page changes.
            doLast {
                val outDir = layout.buildDirectory.dir("generated/sources/wiki/assets/nerolink/wiki").get().asFile
                outDir.mkdirs()
                val pages = mutableListOf<Map<String, String>>()
                val mdFiles = wikiSrcDir.listFiles(java.io.FileFilter { f -> f.isFile && f.name.endsWith(".md") })
                if (mdFiles != null) {
                    mdFiles.sortedBy { it.name }.forEach { f ->
                        val slug = f.name.substring(0, f.name.length - 3)
                        // Title = first '# ' heading if present, else the slug with hyphens as spaces.
                        var title = slug.replace('-', ' ')
                        f.bufferedReader(Charsets.UTF_8).use { r ->
                            while (true) {
                                // trim { it <= ' ' } is Java's String.trim(), as the Groovy original used.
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
        sourceSets["main"].resources.srcDir(generateWikiResources)
    }
}

// ---------------------------------------------------------------------------
// Python helpers for the on-demand asset tasks below (syncModels, genAssets).
// Python is auto-detected (python/py/python3 + pyenv shims); override with -PpythonCmd=<path>.
// ---------------------------------------------------------------------------
val isWindows = System.getProperty("os.name").lowercase().contains("win")

fun pyenvRoot(): String? {
    var root = System.getenv("PYENV_ROOT") ?: System.getenv("PYENV")
    if (root.isNullOrEmpty() && !System.getenv("USERPROFILE").isNullOrEmpty()) {
        root = System.getenv("USERPROFILE") + "\\.pyenv\\pyenv-win"
    }
    if (root.isNullOrEmpty() && !System.getenv("HOME").isNullOrEmpty()) {
        root = System.getenv("HOME") + "/.pyenv"
    }
    return root
}

data class ProcResult(val exit: Int, val out: String, val err: String)

/** Runs a command in `dir`, draining stdout/stderr (so a chatty child never blocks), and waits for it. */
fun runCommand(command: List<String>, dir: File): ProcResult {
    val full = if (isWindows) listOf("cmd", "/c") + command else command
    val proc = ProcessBuilder(full).directory(dir).start()
    var err = ""
    val errReader = Thread { err = proc.errorStream.bufferedReader().readText() }
    errReader.start()
    val out = proc.inputStream.bufferedReader().readText()
    errReader.join()
    return ProcResult(proc.waitFor(), out, err)
}

/** The Python commands to try, in order: -PpythonCmd, python/py/python3, then the pyenv shim and binary. */
fun pythonCandidates(pythonOverride: String?, pyenv: String?): List<List<String>> {
    val candidates = mutableListOf<List<String>>()
    if (!pythonOverride.isNullOrEmpty()) {
        candidates += listOf(pythonOverride)
    }
    candidates += listOf(listOf("python"), listOf("py"), listOf("python3"))
    if (!pyenv.isNullOrEmpty()) {
        val r = pyenv.replace(Regex("""[\\/]+$"""), "")
        candidates += listOf(r + (if (isWindows) "\\shims\\python.bat" else "/shims/python"))
        candidates += listOf(r + (if (isWindows) "\\bin\\python.exe" else "/bin/python"))
    }
    return candidates
}

/** The first candidate whose `--version` exits 0, or null. */
fun findPython(candidates: List<List<String>>, repoRoot: File): List<String>? {
    for (c in candidates) {
        try {
            if (runCommand(c + "--version", repoRoot).exit == 0) {
                return c
            }
        } catch (ignored: Exception) {
        }
    }
    return null
}

/** Runs one repo Python tool, echoing its stdout and failing the build (with its stderr) on a non-zero exit. */
fun runPythonTool(python: List<String>, args: List<String>, repoRoot: File, label: String) {
    val proc = runCommand(python + args, repoRoot)
    if (proc.out.isNotEmpty()) {
        println(proc.out.trim())
    }
    if (proc.exit != 0) {
        throw GradleException("$label failed (exit ${proc.exit}):\n${proc.err}")
    }
}

// ---------------------------------------------------------------------------
// Bidirectional Blockbench <-> Java entity-model sync for the MULTILOADER.
// Runs the shared tools/model_sync.py with --multiloader, so it operates on
// common/src/main/java (the entity model classes carry the
// model_sync:begin/end markers) + the repo-root art/blockbench/entity/*.bbmodel.
// Standalone (NOT auto-wired into compileJava — keeps the green build free of a
// hard Python requirement); run it deliberately when you edit a .bbmodel or the
// marked Java cube block:
//   ./gradlew syncModels                          # auto direction (newest wins)
//   ./gradlew syncModels -PmodelSyncArgs=--check  # report drift, write nothing
//   ./gradlew syncModels -PmodelSyncArgs=--to-java # force .bbmodel -> Java
// Python is auto-detected (python/py/python3 + pyenv shims); override -PpythonCmd=.
// ---------------------------------------------------------------------------
tasks.register("syncModels") {
    group = "nerolink"
    description = "Sync entity-model Blockbench <-> Java for common (tools/model_sync.py --multiloader)."
    // <repo> = the project root (now flattened); run python from there so tools/model_sync.py resolves.
    val repoRoot = rootProject.projectDir
    val pythonOverride = providers.gradleProperty("pythonCmd").orNull
    val pyenv = pyenvRoot()
    val extraArgs = providers.gradleProperty("modelSyncArgs").getOrElse("").split(' ').filter { it.isNotEmpty() }
    doLast {
        val candidates = pythonCandidates(pythonOverride, pyenv)
        val python = findPython(candidates, repoRoot)
                ?: throw GradleException(
                        "model_sync: no Python found (tried $candidates); set -PpythonCmd=<path>. " +
                        "Detected pyenv root: $pyenv")
        runPythonTool(python, listOf("tools/model_sync.py", "--multiloader") + extraArgs, repoRoot, "model_sync")
    }
}

// ---------------------------------------------------------------------------
// Regenerate procedural textures + Blockbench block/item models for the MULTILOADER
// (tools/gen_textures.py + gen_bbmodels.py with --multiloader). Both are ADDITIVE — they
// skip any asset that already exists, so reruns only fill gaps and never overwrite
// committed/edited art. gen_textures needs Pillow (skips gracefully without it). Run on
// demand: `./gradlew genAssets`. Python auto-detected; override -PpythonCmd=.
// ---------------------------------------------------------------------------
tasks.register("genAssets") {
    group = "nerolink"
    description = "Regenerate textures + Blockbench block/item models into common (additive)."
    val repoRoot = rootProject.projectDir
    val pythonOverride = providers.gradleProperty("pythonCmd").orNull
    val pyenv = pyenvRoot()
    doLast {
        val python = findPython(pythonCandidates(pythonOverride, pyenv), repoRoot)
                ?: throw GradleException("genAssets: no Python found; set -PpythonCmd=<path>. pyenv root: $pyenv")
        listOf("tools/gen_textures.py", "tools/gen_bbmodels.py").forEach { script ->
            runPythonTool(python, listOf(script, "--multiloader"), repoRoot, script)
        }
    }
}
