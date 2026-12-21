package ru.jeronimo701.evatv

internal enum class PlaybackDirection { UP, DOWN, LEFT, RIGHT }
internal enum class PlaybackArrow { NEXT, PREVIOUS, SEEK_FORWARD, SEEK_BACK, CHANNELS_START, CHANNELS_BOTTOM, INFO_END, INFO_TOP, NONE }

internal object PlaybackKeys {
    fun action(direction:PlaybackDirection,scheme:Int,archive:Boolean,reverseLiveVertical:Boolean=false):PlaybackArrow =
        if(scheme==1) when(direction){
            PlaybackDirection.LEFT -> if(archive)PlaybackArrow.SEEK_BACK else PlaybackArrow.PREVIOUS
            PlaybackDirection.RIGHT -> if(archive)PlaybackArrow.SEEK_FORWARD else PlaybackArrow.NEXT
            PlaybackDirection.UP -> if(archive)PlaybackArrow.NONE else PlaybackArrow.INFO_TOP
            PlaybackDirection.DOWN -> PlaybackArrow.CHANNELS_BOTTOM
        }else when(direction){
            PlaybackDirection.UP -> if(archive)PlaybackArrow.SEEK_FORWARD else if(scheme==0&&reverseLiveVertical)PlaybackArrow.PREVIOUS else PlaybackArrow.NEXT
            PlaybackDirection.DOWN -> if(archive)PlaybackArrow.SEEK_BACK else if(scheme==0&&reverseLiveVertical)PlaybackArrow.NEXT else PlaybackArrow.PREVIOUS
            PlaybackDirection.LEFT -> PlaybackArrow.CHANNELS_START
            PlaybackDirection.RIGHT -> if(archive)PlaybackArrow.NONE else PlaybackArrow.INFO_END
        }
}
