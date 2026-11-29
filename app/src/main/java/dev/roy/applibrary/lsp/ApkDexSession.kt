package dev.roy.applibrary.lsp

import org.luckypray.dexkit.DexKitBridge
import java.io.Closeable

internal class ApkDexSession(sourceDir: String) : Closeable {
    val bridge: DexKitBridge = requireNotNull(DexKitBridge.create(sourceDir)) {
        "Failed to open DexKitBridge for $sourceDir"
    }

    override fun close() {
        bridge.close()
    }
}
