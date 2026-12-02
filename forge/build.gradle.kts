import za.co.neroland.gradle.nerolandNode

// A Forge node (:forge:<mc>). The shared setup is za.co.neroland.forge; this adds what NeroLink needs.
plugins {
    id("za.co.neroland.forge")
}

val node = nerolandNode

dependencies {
    // netty-codec-http for the bridge's HTTP/WebSocket server, embedded on the 1.21.x lines that do not bundle it.
    node.prop("netty_codec_http_version_${node.mc}")?.let { nettyHttp ->
        implementation("io.netty:netty-codec-http:$nettyHttp")
        "jarJar"("io.netty:netty-codec-http:$nettyHttp")
    }
}
