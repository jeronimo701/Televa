package ru.jeronimo701.evatv

import android.graphics.Color

data class TvColors(val background: Int, val surface: Int, val accent: Int, val text: Int, val secondary: Int) {
    companion object {
        val choices = listOf("red", "amber", "ice", "mint", "yellow")
        val labels = listOf("Красный", "Янтарный", "Ледяной синий", "Мятный", "Ярко-жёлтый")
        fun forChoice(id: String): TvColors = when (id) {
            "yellow" -> TvColors(0xff101010.toInt(),0xff252424.toInt(),0xffffdf36.toInt(),Color.WHITE,0xffd0c8b7.toInt())
            "amber" -> TvColors(0xff101010.toInt(),0xff252424.toInt(),0xffffcb55.toInt(),Color.WHITE,0xffd0c8b7.toInt())
            "ice" -> TvColors(0xff111722.toInt(),0xff232c40.toInt(),0xffb5caff.toInt(),Color.WHITE,0xffc7cfdf.toInt())
            "mint" -> TvColors(0xff101c1b.toInt(),0xff203331.toInt(),0xff75e4c4.toInt(),Color.WHITE,0xffc5d8d1.toInt())
            else -> TvColors(0xff141415.toInt(),0xff29292c.toInt(),0xffff6064.toInt(),Color.WHITE,0xffd1cdd0.toInt())
        }
    }
}