package com.mistygomoku.auto

internal object NativeEngine {
    init {
        System.loadLibrary("gomoku_bridge")
    }

    external fun nativeInitialize(engineDirectory: String): Boolean

    external fun nativeSearch(
        cells: IntArray,
        playerStone: Int,
        thinkSeconds: Int,
        threadCount: Int,
        hashMegabytes: Int,
    ): String?

    external fun nativeStop()
}
