package io.github.mangi.eta.ui.screens.prompts

import io.github.mangi.eta.agent.prompt.PromptCustomization
import io.github.mangi.eta.agent.prompt.SystemPromptDefault
import io.github.mangi.eta.agent.prompt.SystemPromptSegment

internal data class PromptEditDiff(
    val changedSegments: List<SegmentDelta>,
) {
    data class SegmentDelta(
        val segment: SystemPromptSegment,
        val beforeChars: Int,
        val afterChars: Int,
    )

    companion object {
        fun of(
            defaults: List<SystemPromptDefault>,
            before: PromptCustomization,
            after: PromptCustomization,
        ): PromptEditDiff {
            fun value(profile: PromptCustomization, item: SystemPromptDefault): String {
                val full = profile.overrideFor(SystemPromptSegment.FULL)
                return when {
                    item.segment == SystemPromptSegment.FULL -> full.orEmpty()
                    full != null && !item.segment.remotePersona -> ""
                    else -> profile.overrideFor(item.segment) ?: item.text
                }
            }
            val segments = if (before.overrideFor(SystemPromptSegment.FULL) != null ||
                after.overrideFor(SystemPromptSegment.FULL) != null
            ) listOf(SystemPromptDefault(SystemPromptSegment.FULL, "")) + defaults else defaults
            return PromptEditDiff(segments.mapNotNull { definition ->
                val previous = value(before, definition)
                val next = value(after, definition)
                if (previous == next) null else SegmentDelta(definition.segment, previous.length, next.length)
            })
        }
    }
}
