import za.co.neroland.gradle.nerolandNode

// A Fabric node (:fabric:<mc>). The shared setup is za.co.neroland.fabric; this adds what NeroLink needs.
plugins {
    id("za.co.neroland.fabric")
}

val node = nerolandNode

dependencies {
    // netty-codec-http for the bridge's HTTP/WebSocket server, embedded on the 1.21.x lines that do not bundle it.
    node.prop("netty_codec_http_version_${node.mc}")?.let { nettyHttp ->
        implementation("io.netty:netty-codec-http:$nettyHttp")
        "include"("io.netty:netty-codec-http:$nettyHttp")
    }
}
