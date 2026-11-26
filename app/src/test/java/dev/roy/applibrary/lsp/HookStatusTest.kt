package dev.roy.applibrary.lsp

import org.junit.Assert.assertEquals
import org.junit.Test

class HookStatusTest {
    @Test
    fun statusMappingReflectsLiveHeartbeat() {
        assertEquals("模块已激活", HookStatus.shortText(FeatureConfig.STATUS_INSTALLED, alive = true))
        assertEquals("待重启生效", HookStatus.shortText(FeatureConfig.STATUS_INSTALLED, alive = true, pendingRestart = true))
        assertEquals(HookStatus.Dot.GREEN, HookStatus.dot(FeatureConfig.STATUS_INSTALLED, alive = true))
        assertEquals(HookStatus.Dot.AMBER, HookStatus.dot(FeatureConfig.STATUS_INSTALLED, alive = true, pendingRestart = true))
    }
}
