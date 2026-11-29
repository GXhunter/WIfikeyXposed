package com.ty.wifikeyxposed

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.util.Log
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import java.util.concurrent.CopyOnWriteArraySet

/**
 * 模块 Application — 按 libxposed 官方示例模式全局唯一一次注册 XposedServiceHelper 监听。
 */
class ModuleApp : Application(), XposedServiceHelper.OnServiceListener {

    enum class ServiceState {
        CONNECTING,
        CONNECTED,
        UNAVAILABLE
    }

    interface ServiceStateListener {
        fun onServiceStateChanged(state: ServiceState, service: XposedService?, error: String?)
    }

    companion object {
        private const val TAG = "WiFiKeyModuleApp"
        private val mainHandler = Handler(Looper.getMainLooper())

        @Volatile
        var service: XposedService? = null
            private set

        @Volatile
        var serviceState: ServiceState = ServiceState.CONNECTING
            private set

        @Volatile
        var lastError: String? = null
            private set

        private val stateListeners = CopyOnWriteArraySet<ServiceStateListener>()

        fun addServiceStateListener(listener: ServiceStateListener, notifyImmediately: Boolean) {
            stateListeners.add(listener)
            if (notifyImmediately) {
                listener.onServiceStateChanged(serviceState, service, lastError)
            }
        }

        fun removeServiceStateListener(listener: ServiceStateListener) {
            stateListeners.remove(listener)
        }

        private fun dispatchState(state: ServiceState, svc: XposedService?, error: String?) {
            val notify = Runnable {
                service = svc
                serviceState = state
                lastError = error
                stateListeners.forEach { it.onServiceStateChanged(state, svc, error) }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                notify.run()
            } else {
                mainHandler.post(notify)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        try {
            // registerListener 全局仅调用一次
            Log.d(TAG, "Registering XposedServiceHelper listener")
            XposedServiceHelper.registerListener(this)
        } catch (e: Exception) {
            Log.e(TAG, "XposedServiceHelper.registerListener failed", e)
            dispatchState(
                ServiceState.UNAVAILABLE,
                null,
                "注册 LSPosed 服务监听失败: ${e.message ?: e.javaClass.simpleName}"
            )
        }
    }

    override fun onServiceBind(service: XposedService) {
        Log.i(TAG, "XposedService bound")
        dispatchState(ServiceState.CONNECTED, service, null)
    }

    override fun onServiceDied(service: XposedService) {
        Log.w(TAG, "XposedService died")
        dispatchState(ServiceState.UNAVAILABLE, null, "LSPosed 服务连接已断开，请重新打开设置页")
    }
}
