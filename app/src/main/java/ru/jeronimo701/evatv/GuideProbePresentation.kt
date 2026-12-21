package ru.jeronimo701.evatv

import java.util.Locale

internal object GuideProbePresentation {
    data class Status(val text: String, val color: Int? = null)
    const val SUCCESS = 0xFF8EE6A0.toInt()
    const val FAILURE = 0xFFFF8B91.toInt()

    private fun received(bytes: Int): String = when {
        bytes < 1024 -> "$bytes Б"
        bytes < GuideProbe.BYTE_LIMIT -> String.format(Locale.getDefault(), "%.1f КБ", bytes / 1024.0)
        else -> "1 МБ"
    }

    fun describe(result: GuideProbe.Result?): Status {
        if (result == null) return Status("Проверяем…")
        val bytes = result.bytesRead
        if (result.state == GuideProbe.State.BYTES && (bytes >= GuideProbe.BYTE_LIMIT || result.ended && bytes > 0)) {
            return Status("Проверка завершена · " + if (bytes >= GuideProbe.BYTE_LIMIT) "получен 1 МБ"
                else "получено " + received(bytes) + " (весь файл)", SUCCESS)
        }
        val reason = when (result.state) {
            GuideProbe.State.BYTES -> "Недостаточно данных"
            GuideProbe.State.UNCONFIRMED -> "Формат не подтверждён"
            GuideProbe.State.WRONG_FORMAT -> "Ответ не похож на XMLTV/GZIP"
            GuideProbe.State.HTTP_ERROR -> "Сервер ответил HTTP " + (result.httpCode ?: "?")
            GuideProbe.State.TIMEOUT -> "Тайм-аут"
            GuideProbe.State.NO_BYTES -> "Ответ без данных"
            GuideProbe.State.INCOMPLETE -> "Ответ оборвался"
            GuideProbe.State.REDIRECT_BLOCKED -> "Перенаправление заблокировано"
            GuideProbe.State.NETWORK_ERROR -> "Нет соединения или ответ прерван"
            GuideProbe.State.INVALID_URL -> "Некорректный адрес"
        }
        return Status(reason + if (bytes > 0) " · получено " + received(bytes) else "", FAILURE)
    }
}
