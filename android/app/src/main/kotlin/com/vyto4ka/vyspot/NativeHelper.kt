package com.vyto4ka.vyspot

object NativeHelper {
    private val loaded: Boolean = runCatching {
        System.loadLibrary("cpu_affinity")
        true
    }.getOrDefault(false)

    @JvmStatic
    private external fun nativeAvoidEfficiencyCores(): Boolean

    /**
     * Moves the calling thread (Flutter UI/Raster) off slow efficiency cores on big.LITTLE SoCs.
     */
    fun avoidEfficiencyCores(): Boolean {
        if (!loaded) return false
        return runCatching { nativeAvoidEfficiencyCores() }.getOrDefault(false)
    }
}
