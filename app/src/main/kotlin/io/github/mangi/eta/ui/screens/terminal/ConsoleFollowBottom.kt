package io.github.mangi.eta.ui.screens.terminal

internal enum class ConsoleFollowBottom {
    FOLLOWING,
    READING_HISTORY;

    fun onUserScroll(deltaY: Float, atBottom: Boolean): ConsoleFollowBottom = when {
        deltaY > 0f && !atBottom -> READING_HISTORY
        deltaY < 0f && atBottom -> FOLLOWING
        else -> this
    }

    fun onTerminalInput(): ConsoleFollowBottom = FOLLOWING

    fun anchorIndex(lineCount: Int, altScreenActive: Boolean, selecting: Boolean): Int? = when {
        selecting || lineCount == 0 -> null
        altScreenActive -> 0
        this == FOLLOWING -> lineCount - 1
        else -> null
    }
}
