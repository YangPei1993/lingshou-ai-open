package com.lingshou.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VirtualScreenChecks {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    @Test fun testShellServiceRefusesInstallersPermissionControllersAndSettings() {
        assertTrue(VirtualDisplayUserService.componentAllowed("com.google.android.deskclock/com.android.deskclock.DeskClock"))
        listOf("com.android.packageinstaller/.InstallStart", "com.google.android.packageinstaller/com.android.packageinstaller.InstallStart",
            "com.miui.packageinstaller/com.miui.A", "com.android.permissioncontroller/com.android.X",
            "com.google.android.permissioncontroller/com.android.X", "com.android.settings/com.android.settings.Settings",
            "com.miui.securitycenter/com.miui.A").forEach { assertFalse(it, VirtualDisplayUserService.componentAllowed(it)) }
        // 只接受“包名/类名”，不接受命令拼接或参数。
        listOf("", "com.a/.B; reboot", "com.a/B --user 0", "-n com.a/B", "com.a", "com.a/B\nrm").forEach {
            assertFalse(it, VirtualDisplayUserService.componentAllowed(it))
        }
    }
    @Test fun testVirtualScreenIsOffByDefaultAndInactiveWithoutShizuku() {
        assertFalse(VirtualScreen.active)
        assertTrue(VirtualScreen.status(instrumentation.targetContext) != VirtualScreen.Status.READY || VirtualScreen.installed(instrumentation.targetContext))
    }
}
