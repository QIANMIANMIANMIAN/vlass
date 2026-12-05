package com.mian.glas

import android.util.Log
import com.mian.glas.bar.BarController
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import java.util.concurrent.ConcurrentHashMap

/**
 * vlass — OriginOS 官方应用的 Liquid Glass 底栏。
 * 只注入 [Targets] 里声明的官方应用，其他进程一律不动。
 */
class HookEntry : XposedModule() {

    private val controllers = ConcurrentHashMap<String, BarController>()

    override fun onModuleLoaded(param: XposedModuleInterface.ModuleLoadedParam) {
        log(Log.INFO, TAG, "module loaded in ${param.processName}, api=${getApiVersion()}")
    }

    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        val pkg = param.packageName
        val target = Targets.find(pkg) ?: return
        if (controllers.containsKey(pkg)) return
        val controller = BarController(this, target)
        controller.install()
        controllers[pkg] = controller
        log(Log.INFO, TAG, "installed for $pkg")
    }

    private companion object {
        const val TAG = "vlass"
    }
}