package com.jarvis.assistant.voice

import kotlin.math.abs
import kotlin.math.min

/**
 * Decide se o texto reconhecido pelo Vosk contém a palavra de ativação.
 *
 * O modelo pequeno em português quase nunca escreve "Jarvis" exatamente assim (ele pode
 * ouvir "Jarbas", "já vis", "garvis"...). Por isso a comparação é tolerante:
 *  1. ignora maiúsculas, acentos e pontuação;
 *  2. aceita variantes conhecidas da palavra padrão;
 *  3. junta palavras vizinhas ("já" + "vis" -> "javis");
 *  4. aceita pequenas diferenças (distância de edição) conforme o tamanho da palavra.
 *
 * Kotlin puro, sem Android.
 */
object WakeWordMatcher {

    /** Erros típicos do reconhecedor para a palavra padrão (já sem acentos). */
    private val VARIANTS: Map<String, Set<String>> = mapOf(
        "jarvis" to setOf(
            "jarbas", "jarbis", "jarvi", "jarves", "jarvez", "garvis", "charvis", "chavis",
            "javis", "jervis", "gervis", "jarvy", "zarvis", "jarvic", "jarvish", "jarvice", "jarvys",
        ),
    )

    fun matches(heard: String, wakeWord: String): Boolean {
        val target = SpeechParser.normalize(wakeWord)
        if (target.isEmpty()) return false
        val words = SpeechParser.normalize(heard).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return false

        val targetJoined = target.replace(" ", "")
        val targetWords = target.count { it == ' ' } + 1

        // Janelas de (n-1)..(n+1) palavras coladas, onde n = palavras da palavra de ativação.
        for (size in maxOf(1, targetWords - 1)..(targetWords + 1)) {
            if (size > words.size) break
            for (start in 0..(words.size - size)) {
                val candidate = words.subList(start, start + size).joinToString("")
                if (similar(candidate, targetJoined)) return true
            }
        }
        return false
    }

    private fun similar(candidate: String, target: String): Boolean {
        if (candidate == target) return true
        if (VARIANTS[target]?.contains(candidate) == true) return true

        val maxDistance = when {
            target.length <= 4 -> 0      // palavras curtas: só exata (evita falso positivo)
            target.length <= 7 -> 1
            else -> 2
        }
        if (maxDistance == 0 || abs(candidate.length - target.length) > maxDistance) return false
        return editDistance(candidate, target) <= maxDistance
    }

    /** Distância de Levenshtein clássica. */
    private fun editDistance(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = min(min(current[j - 1] + 1, previous[j] + 1), previous[j - 1] + cost)
            }
            val tmp = previous
            previous = current
            current = tmp
        }
        return previous[b.length]
    }
}
