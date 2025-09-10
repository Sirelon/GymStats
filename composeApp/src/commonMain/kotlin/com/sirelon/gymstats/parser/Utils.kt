package com.sirelon.gymstats.parser

import kotlinx.datetime.LocalDate
import kotlinx.datetime.format.Padding
import kotlinx.datetime.format.char

// replace Cyrillic/Latin variants of "x"
fun normalizeMultipliers(s: String): String =
    s.replace('×', 'x')
        .replace('Х', 'x')
        .replace('х', 'x')
        .replace('X', 'x')

// detect date lines like "14.08.24"
fun isDateLine(line: String): Boolean =
    line.trim().matches(Regex("""\d{2}\.\d{2}\.\d{2}"""))

// parse dd.MM.yy into LocalDate
private val dateFormat = LocalDate.Format {
    day(Padding.ZERO); char('.')
    monthNumber(Padding.ZERO); char('.')
    yearTwoDigits(2000)
}
fun parseDate(line: String): LocalDate =
    dateFormat.parse(line.trim())

// simple check if line contains "rest/відпочинок"
fun isRestLine(s: String): Boolean =
    s.trim().lowercase().contains("відпоч")

// look ahead to next non-blank line
fun nextNonBlank(lines: List<String>, fromIndex: Int): Pair<Int, String>? {
    var i = fromIndex
    while (i < lines.size) {
        val t = lines[i].trim()
        if (t.isNotEmpty()) return i to t
        i++
    }
    return null
}

// split "exerciseName + numeric tail"
fun splitNameAndRest(line: String): Pair<String, String> {
    val trimmed = line.trim().removeSuffix(";").trim()
    val idx = Regex("""(?=\d)""").find(trimmed)?.range?.first ?: -1
    return if (idx >= 0)
        trimmed.substring(0, idx).trim() to trimmed.substring(idx).trim()
    else
        trimmed to ""
}