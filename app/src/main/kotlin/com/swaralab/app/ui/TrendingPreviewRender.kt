package com.swaralab.app.ui

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * [accept] runs back on the caller's dispatcher and takes file ownership only by returning
 * true. In particular, cancellation during the Default -> main handoff still cleans up.
 * The existing synthesizer is non-suspending, so its work may finish after cancellation,
 * but its output cannot be played or left behind by a cancelled request.
 */
internal suspend fun renderTrendingPreview(
    directory: File,
    render: (File) -> Boolean,
    validate: (File) -> Boolean,
    accept: (TrendingPreviewFiles) -> Boolean,
) {
    val files = TrendingPreviewFiles(directory)
    var transferred = false
    try {
        withContext(Dispatchers.Default) {
            ensureActive()
            check(render(files.partial)) { "Preview render failed" }
            ensureActive()
            check(validate(files.partial)) { "Invalid preview format" }
            files.publish()
            ensureActive()
        }
        transferred = accept(files)
    } finally {
        if (!transferred) files.delete()
    }
}
