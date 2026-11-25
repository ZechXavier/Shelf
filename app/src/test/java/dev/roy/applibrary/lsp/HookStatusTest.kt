package dev.roy.applibrary.lsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HookStatusTest {
    @Test fun `null status means not reported yet`() {
        assertEquals(
            "桌面端状态：尚未上报（桌面进程未启动，或改动开关后未重启作用域）",
            HookStatus.text(null, "", 0L),
        )
        assertEquals(HookStatus.Dot.GREY, HookStatus.dot(null))
    }

    @Test fun `installed status shows time suffix and green dot`() {
        val text = HookStatus.text(FeatureConfig.STATUS_INSTALLED, "", 1795589700000L)
        assertTrue(text.startsWith("桌面端状态：已安装（"))
        assertTrue(text.endsWith("）"))
        assertEquals(HookStatus.Dot.GREEN, HookStatus.dot(FeatureConfig.STATUS_INSTALLED))
    }

    @Test fun `installed without time has no suffix`() {
        assertEquals("桌面端状态：已安装", HookStatus.text(FeatureConfig.STATUS_INSTALLED, "", 0L))
    }

    @Test fun `disabled status says switch is off`() {
        assertEquals(
            "桌面端状态：开关未开启",
            HookStatus.text(FeatureConfig.STATUS_DISABLED, "", 0L),
        )
        assertEquals(HookStatus.Dot.GREY, HookStatus.dot(FeatureConfig.STATUS_DISABLED))
    }

    @Test fun `unavailable status carries the failure detail and red dot`() {
        val detail = "ClassNotFoundException: com.android.launcher3.Foo"
        val text = HookStatus.text(FeatureConfig.STATUS_UNAVAILABLE, detail, 0L)
        assertEquals("桌面端状态：安装失败：$detail", text)
        assertEquals(HookStatus.Dot.RED, HookStatus.dot(FeatureConfig.STATUS_UNAVAILABLE))
    }

    @Test fun `prefs unavailable status carries detail and red dot`() {
        val text = HookStatus.text(
            FeatureConfig.STATUS_PREFS_UNAVAILABLE,
            "RemoteException",
            0L,
        )
        assertEquals("桌面端状态：配置读取失败：RemoteException", text)
        assertEquals(HookStatus.Dot.RED, HookStatus.dot(FeatureConfig.STATUS_PREFS_UNAVAILABLE))
    }

    @Test fun `unknown status value falls back to not reported`() {
        assertEquals(
            "桌面端状态：尚未上报（桌面进程未启动，或改动开关后未重启作用域）",
            HookStatus.text("something_else", "", 0L),
        )
        assertEquals(HookStatus.Dot.GREY, HookStatus.dot("something_else"))
    }

    @Test fun `short text maps every status to one hero word`() {
        assertEquals("已安装", HookStatus.shortText(FeatureConfig.STATUS_INSTALLED))
        assertEquals("开关未开启", HookStatus.shortText(FeatureConfig.STATUS_DISABLED))
        assertEquals("安装失败", HookStatus.shortText(FeatureConfig.STATUS_UNAVAILABLE))
        assertEquals("配置读取失败", HookStatus.shortText(FeatureConfig.STATUS_PREFS_UNAVAILABLE))
        assertEquals("尚未上报", HookStatus.shortText(null))
        assertEquals("尚未上报", HookStatus.shortText("something_else"))
    }
}
