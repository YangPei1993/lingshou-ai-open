package com.lingshou.ai.core

fun permissionPromptChecks(case: (String, () -> Unit) -> Unit) {
    val pkg = "com.miui.securitycenter"
    val activity = "com.miui.permcenter.settings.InstalledPermissionDialog"
    val base = RunConfig("a.game", aiEnabled = true, rulesText = "启动游戏", agentMode = true, fullAccess = true)
    fun engine(c: RunConfig = base) = ExplorerEngine(SessionState(c, "permission", 0, 0, 1))
    case("permission prompts need full access, a trusted system identity and an exact activity") {
        check(!engine(base.copy(fullAccess = false)).enterPermissionPrompt(pkg, activity, true, 1))
        check(!engine().enterPermissionPrompt(pkg, activity, false, 1))
        check(!engine().enterPermissionPrompt(pkg, "com.miui.permcenter.permissions.PermissionsEditorActivity", true, 1))
        check(!engine().enterPermissionPrompt(pkg + ".fake", activity, true, 1))
        check(!engine().enterPermissionPrompt("com.android.packageinstaller", "com.android.packageinstaller.PackageInstallerActivity", true, 1))
        check(AppMatcher.blocked(pkg) && AppMatcher.resolve(pkg, listOf(AppMatcher.App("权限", pkg))) == null)
    }
    case("temporary permission scope does not consume app slots and disappears when returning") {
        val extras = (1..RunConfig.MAX_EXTRA_APPS).map { "other.app$it" }
        val e = engine(base.copy(extraPackages = extras))
        check(e.enterPermissionPrompt(pkg, activity, true, 10))
        check(e.state.config.targetPackage == pkg && e.state.config.allowedPackages.contains("a.game"))
        check(e.state.config.extraPackages == extras)
        check(!e.authorizeApp("forbidden.extra"))
        check(e.followApp("a.game", 20))
        check(e.state.config == base.copy(extraPackages = extras))
        check(pkg !in e.state.config.allowedPackages)
    }
    case("a permission prompt allows either model decision while typing and app launching remain unavailable") {
        val e = engine(); check(e.enterPermissionPrompt(pkg, activity, true, 10))
        val c = e.state.config
        val o = Observation(pkg, "p", "c", listOf("是否允许"), listOf(Target("allow", "", "允许"), Target("deny", "", "拒绝"),
            Target("password", "", "", editable = true, hint = "密码")))
        check(!GamePolicy.observationUsable(o, base))
        check(GamePolicy.observationUsable(o, c))
        for (key in listOf("allow", "deny")) check(GamePolicy.permits(Action(ActionKind.CLICK, "x", key, "p", "rule"), o, c, true))
        check(!GamePolicy.permits(Action(ActionKind.TYPE, "x", "password", "p", "rule", text = "abc"), o, c, true))
        check(!GamePolicy.permits(Action(ActionKind.OPEN_APP, "x", pageId = "p", purpose = "rule", text = "a.game"), o, c, true))
    }
    case("checkpoint never reauthorizes a transient permission controller") {
        val e = engine(); check(e.enterPermissionPrompt(pkg, activity, true, 10))
        val restored = CheckpointCodec.decode(CheckpointCodec.encode(e.state)).config
        check(restored == base && restored.permissionPrompt == null)
        check(pkg !in restored.allowedPackages)
    }
    case("permission result cannot automatically authorize an app that the model has not planned") {
        val e = engine(); check(e.enterPermissionPrompt(pkg, activity, true, 10))
        check(!e.followPermissionResult("next.game", false, 20))
        check(!e.followPermissionResult("com.android.settings", true, 20))
        check(!e.followPermissionResult("com.android.packageinstaller", true, 20))
        check(!e.followPermissionResult("next.game", true, 20))
        check(e.followApp("a.game", 21))
        check(e.registerApplicationPlan(listOf(PlannedApplication("next.game", "继续原任务")), 22))
        check(e.followApp("next.game", 23))
        check(e.state.config.targetPackage == "next.game" && "a.game" in e.state.config.allowedPackages)
        check(e.state.config.permissionPrompt == null && pkg !in e.state.config.allowedPackages)
    }
}
