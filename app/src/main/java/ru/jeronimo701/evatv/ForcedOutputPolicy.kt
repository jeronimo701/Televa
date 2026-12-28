package ru.jeronimo701.evatv

/** Rendering decision separate from Android so attach/reparent/unsupported transitions are tested. */
internal enum class ForcedOutput { ORIGINAL, WAIT, TEXTURE, FALLBACK }
internal object ForcedOutputPolicy {
    fun choose(mode:ChannelAspectMode,hasPlayer:Boolean,attached:Boolean,hardware:Boolean,canSetSurface:Boolean,failed:Boolean):ForcedOutput =
        when{
            mode==ChannelAspectMode.AUTO||!hasPlayer -> ForcedOutput.ORIGINAL
            !attached -> ForcedOutput.WAIT
            failed||!hardware||!canSetSurface -> ForcedOutput.FALLBACK
            else -> ForcedOutput.TEXTURE
        }
}
