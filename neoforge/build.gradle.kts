import za.co.neroland.gradle.nerolandNode

// A NeoForge node (:neoforge:<mc>). The shared setup is za.co.neroland.neoforge; this adds what NeroLink needs.
plugins {
    id("za.co.neroland.neoforge")
}

val node = nerolandNode

sourceSets.test.get().resources.srcDir("${rootProject.projectDir}/common/src/test/resources")

dependencies {
    // netty-codec-http for the bridge's HTTP/WebSocket server: Minecraft bundles it from 1.21.9 on, so the older
    // 1.21.x cells embed it (pinned to the netty version that line ships) via JarJar.
    node.prop("netty_codec_http_version_${node.mc}")?.let { nettyHttp ->
        "jarJar"(implementation("io.netty:netty-codec-http:$nettyHttp")!!)
    }
}
