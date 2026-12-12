package com.mistygomoku.auto

import android.content.Context
import java.io.File

internal object EngineAssets {
    fun installIfNeeded(context: Context): File {
        val directory = File(context.filesDir, "engine")
        if (!directory.exists() && !directory.mkdirs()) {
            throw IllegalStateException("无法创建本地引擎目录")
        }

        val assetNames = context.assets.list("engine")
            ?: throw IllegalStateException("APK 中缺少 Rapfi 引擎文件")
        for (name in assetNames) {
            val destination = File(directory, name)
            if (destination.isFile && destination.length() > 0L) {
                continue
            }

            context.assets.open("engine/$name").use { input ->
                destination.outputStream().use { output -> input.copyTo(output) }
            }
        }
        return directory
    }
}
