package com.jarvis.assistant.routine

import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Textos falados e exibidos pela rotina (Kotlin puro, testável). */
object RoutineText {

    private val PT_BR: Locale = Locale.forLanguageTag("pt-BR")

    /** A rotina é matinal, mas se for testada à tarde ou à noite a saudação acompanha. */
    fun greetingFor(hour: Int): String = when (hour) {
        in 5..11 -> "Bom dia"
        in 12..17 -> "Boa tarde"
        else -> "Boa noite"
    }

    /** "07:32" */
    fun timeLabel(time: LocalTime): String = "%02d:%02d".format(time.hour, time.minute)

    fun timeLabel(hour: Int, minute: Int): String = "%02d:%02d".format(hour, minute)

    /** "quinta-feira, 18 de dezembro" */
    fun dateSpoken(date: LocalDate): String =
        date.format(DateTimeFormatter.ofPattern("EEEE, d 'de' MMMM", PT_BR))

    /** "Quinta-feira, 18 de dezembro" (para o card) */
    fun dateLabel(date: LocalDate): String = dateSpoken(date).replaceFirstChar { it.uppercase() }

    /** "7 horas e 32 minutos", "meio-dia e meia", "1 hora", "meia-noite". */
    fun spokenTime(hour: Int, minute: Int): String {
        val base = when (hour) {
            0 -> "meia-noite"
            12 -> "meio-dia"
            1 -> "1 hora"
            else -> "$hour horas"
        }
        return when (minute) {
            0 -> base
            30 -> "$base e meia"
            1 -> "$base e 1 minuto"
            else -> "$base e $minute minutos"
        }
    }

    /** "São 7 horas e 32 minutos." / "É meio-dia." / "É 1 hora." */
    fun spokenClock(time: LocalTime): String {
        // meia-noite, 1 hora e meio-dia usam "É"; as demais horas usam "São".
        val verb = if (time.hour == 0 || time.hour == 1 || time.hour == 12) "É" else "São"
        return "$verb ${spokenTime(time.hour, time.minute)}"
    }
}
