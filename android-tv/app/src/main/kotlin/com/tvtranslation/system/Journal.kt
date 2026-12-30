package com.tvtranslation.system

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.time.LocalTime
import java.time.format.DateTimeFormatter

object Journal {
    val entries = MutableStateFlow(emptyList<String>())
    private val format = DateTimeFormatter.ofPattern("HH:mm:ss")

    fun record(message: String) {
        val entry = "${LocalTime.now().format(format)}   $message"
        entries.update { listOf(entry) + it.take(99) }
    }
}
