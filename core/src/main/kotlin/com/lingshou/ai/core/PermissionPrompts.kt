package com.lingshou.ai.core

/** 只接管系统已经显示的运行时权限弹窗；不用于打开安装器或权限设置。 */
object PermissionPrompts {
    private val activities = mapOf(
        "com.android.permissioncontroller" to setOf("com.android.permissioncontroller.permission.ui.GrantPermissionsActivity"),
        "com.google.android.permissioncontroller" to setOf("com.android.permissioncontroller.permission.ui.GrantPermissionsActivity"),
        "com.android.packageinstaller" to setOf("com.android.packageinstaller.permission.ui.GrantPermissionsActivity"),
        "com.google.android.packageinstaller" to setOf("com.android.packageinstaller.permission.ui.GrantPermissionsActivity"),
        "com.lbe.security.miui" to setOf("com.android.packageinstaller.permission.ui.GrantPermissionsActivity", "com.android.permissioncontroller.permission.ui.GrantPermissionsActivity"),
        "com.miui.securitycenter" to setOf("com.miui.permcenter.settings.InstalledPermissionDialog"))
    fun controller(pkg: String) = pkg in activities
    fun recognized(pkg: String, activity: String) = activity in activities[pkg].orEmpty()
    data class Scope(val ownerPackage: String, val activity: String)
}
