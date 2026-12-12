package com.swaralab.session

import com.swaralab.domain.learn.GymProgress
import com.swaralab.domain.learn.GymProgressCodec
import java.io.File

/** File-backed Voice Gym progress store (one small JSON document). */
class FileGymProgress(private val file: File) {
    private val codec = GymProgressCodec()

    fun load(): GymProgress {
        if (!file.isFile) return GymProgress()
        return codec.decode(runCatching { file.readText() }.getOrDefault(""))
    }

    fun update(transform: (GymProgress) -> GymProgress): GymProgress {
        val next = transform(load())
        save(next)
        return next
    }

    fun save(progress: GymProgress) {
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(codec.encode(progress))
        }
    }
}
