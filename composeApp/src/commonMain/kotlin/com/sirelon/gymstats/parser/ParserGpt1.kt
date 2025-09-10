package com.sirelon.gymstats.parser

import com.sirelon.gymstats.data.Exercise
import com.sirelon.gymstats.data.ValueType
import com.sirelon.gymstats.data.Workout
import kotlinx.datetime.LocalDate

fun parseWorkouts(text: String): List<Workout> {
    val rawLines = text.lines().map { normalizeMultipliers(it).trim() }
    val lines = rawLines.filter { it.isNotEmpty() || isDateLine(it) }

    val workouts = mutableListOf<Workout>()
    var currentDate: LocalDate? = null

    var i = 0
    while (i < lines.size) {
        val raw = lines[i]

        if (isDateLine(raw)) {
            currentDate = parseDate(raw); i++; continue
        }
        val date = currentDate ?: run { i++; continue }

        // EMOM / ЕМОМ
        run {
            val emomRe =
                Regex("""^(?:EMOM|ЕМОМ)\s+(\d+)\s*[’'\`′]?\s+(.+)$""", RegexOption.IGNORE_CASE)
            val m = emomRe.matchEntire(raw)
            if (m != null) {
                val durationMin = m.groupValues[1]
                val tail = m.groupValues[2].trim()
                val repFirstRe = Regex(
                    """^(\d+)\s+(.+?)\s+(\d+(?:[.,]\d+)?)\s*(кг|kg)\b""",
                    RegexOption.IGNORE_CASE
                )
                val mm = repFirstRe.find(tail)
                if (mm != null) {
                    val rep = mm.groupValues[1].toInt()
                    val exerciseName = mm.groupValues[2].trim()
                    val weight = mm.groupValues[3].replace(',', '.').toFloat()
                    val note: String? = nextNonBlank(
                        lines,
                        i + 1
                    )?.let { (_, nxt) -> if (isRestLine(nxt)) nxt else null }
                    val name = "ЕМОМ ${durationMin}’ $exerciseName"
                    workouts += Workout(
                        instant = date,
                        exercise = Exercise(name),
                        set = 1,
                        rep = rep,
                        value = weight,
                        valueType = ValueType.Kilograms,
                        note = note
                    )
                    i = if (note != null) nextNonBlank(lines, i + 1)!!.first + 1 else i + 1
                    return@run
                }
            }
        }

        // Interval block with title ending ":"
        if (raw.endsWith(":")) {
            val title = raw.removeSuffix(":").trim()
            var j = i + 1
            var distanceMeters: Float? = null
            var rounds: Int? = null
            var restText: String? = null

            while (j < lines.size && !isDateLine(lines[j])) {
                val ln = lines[j].trim().trimEnd(';', '.').trim()
                if (ln.isEmpty()) {
                    j++; continue
                }

                if (distanceMeters == null) {
                    Regex("""\b(\d+)\s*м\b""", RegexOption.IGNORE_CASE).find(ln)?.let { mm ->
                        distanceMeters = mm.groupValues[1].toFloat()
                    }
                }
                if (restText == null && isRestLine(ln)) restText = ln
                Regex(
                    """\b(\d+)\s*(раунд|раундів|раунди|круг|кругів|коло|кіл)\b""",
                    RegexOption.IGNORE_CASE
                )
                    .find(ln)?.let { mm -> rounds = mm.groupValues[1].toInt() }

                val next = lines.getOrNull(j + 1)?.trim()
                if (next == null || next.endsWith(":") || isDateLine(next)) {
                    j++; break
                }
                j++
            }

            if (distanceMeters != null && rounds != null) {
                workouts += Workout(
                    instant = date,
                    exercise = Exercise(title),
                    set = rounds!!,
                    rep = 1,
                    value = distanceMeters!!,
                    valueType = ValueType.Meters,
                    note = restText
                )
            }
            i = j
            continue
        }

        // Fallback single-line rules
        run {
            val (name, rest0) = splitNameAndRest(raw)
            if (name.isBlank() && rest0.isBlank()) {
                i++; return@run
            }
            val ex = Exercise(name)

            // distance like "3x500м"
            Regex("""^\s*(\d+)\s*x\s*(\d+)\s*м\s*$""", RegexOption.IGNORE_CASE).matchEntire(rest0)
                ?.let { m ->
                    val reps = m.groupValues[1].toInt()
                    val meters = m.groupValues[2].toFloat()
                    workouts += Workout(
                        instant = date,
                        exercise = ex,
                        set = 1,
                        rep = reps,
                        value = meters,
                        valueType = ValueType.Meters
                    )
                    i++; return@run
                }

            // pure calories "50 калорій"
            Regex(
                """^\s*(\d+(?:[.,]\d+)?)\s*(кал|ккал|kcal)\s*\.?$""",
                RegexOption.IGNORE_CASE
            ).matchEntire(rest0)?.let { m ->
                val kcal = m.groupValues[1].replace(',', '.').toFloat()
                workouts += Workout(
                    instant = date,
                    exercise = ex,
                    set = 1,
                    rep = 1,
                    value = kcal,
                    valueType = ValueType.Calories
                )
                i++; return@run
            }

            val phrases = rest0.split(';').map { it.trim() }.filter { it.isNotEmpty() }
            var lastWeight: Float? = null

            for (ph in phrases) {
                var p = ph

                // meters inside phrase
                Regex("""(\d+)\s*x\s*(\d+)\s*м""", RegexOption.IGNORE_CASE).find(p)?.let { m ->
                    val reps = m.groupValues[1].toInt()
                    val meters = m.groupValues[2].toFloat()
                    workouts += Workout(
                        instant = date,
                        exercise = ex,
                        set = 1,
                        rep = reps,
                        value = meters,
                        valueType = ValueType.Meters
                    )
                    p = p.removeRange(m.range)
                }

                // explicit weight prefix "70кг"
                Regex("""^\s*(\d+(?:[.,]\d+)?)\s*кг""", RegexOption.IGNORE_CASE).find(p)?.let { m ->
                    lastWeight = m.groupValues[1].replace(',', '.').toFloat()
                    p = p.substring(m.range.last + 1).trim()
                }

                var consumed = true
                while (consumed) {
                    consumed = false

                    // W x S x R
                    Regex("""^\s*(\d+(?:[.,]\d+)?)\s*x\s*(\d+)\s*x\s*(\d+)\s*""")
                        .find(p)?.let { m ->
                            val w = m.groupValues[1].replace(',', '.').toFloat()
                            val s = m.groupValues[2].toInt()
                            val r = m.groupValues[3].toInt()
                            lastWeight = w
                            for (si in 1..s) workouts += Workout(
                                instant = date,
                                exercise = ex,
                                set = si,
                                rep = r,
                                value = w,
                                valueType = ValueType.Kilograms
                            )
                            p = p.substring(m.range.last + 1).trimStart(' ', ',', ';')
                            consumed = true
                        }
                    if (consumed) continue

                    // W x R (+rep list)
                    Regex("""^\s*(\d+(?:[.,]\d+)?)\s*x\s*(\d+)\s*""").find(p)?.let { m ->
                        val w = m.groupValues[1].replace(',', '.').toFloat()
                        val rFirst = m.groupValues[2].toInt()
                        lastWeight = w
                        val reps = mutableListOf(rFirst)
                        p = p.substring(m.range.last + 1).trimStart(' ', ',')
                        while (true) {
                            Regex("""^\s*(\d+)\s*""").find(p)?.let { mm ->
                                reps += mm.groupValues[1].toInt()
                                p = p.substring(mm.range.last + 1).trimStart(' ', ',')
                            } ?: break
                        }
                        reps.forEachIndexed { idx, rep ->
                            workouts += Workout(
                                instant = date,
                                exercise = ex,
                                set = idx + 1,
                                rep = rep,
                                value = w,
                                valueType = ValueType.Kilograms
                            )
                        }
                        consumed = true
                    }
                    if (consumed) continue

                    // pure rep list at lastWeight
                    if (lastWeight != null) {
                        val tmp = mutableListOf<Int>()
                        var pp = p
                        var matched = false
                        while (true) {
                            Regex("""^\s*(\d+)\s*""").find(pp)?.let { mm ->
                                tmp += mm.groupValues[1].toInt()
                                pp = pp.substring(mm.range.last + 1).trimStart(' ', ',')
                                matched = true
                            } ?: break
                        }
                        if (matched) {
                            tmp.forEachIndexed { idx, rep ->
                                workouts += Workout(
                                    instant = date,
                                    exercise = ex,
                                    set = idx + 1,
                                    rep = rep,
                                    value = lastWeight!!,
                                    valueType = ValueType.Kilograms
                                )
                            }
                            p = pp
                            consumed = true
                        }
                    }

                    // calories inside phrase
                    Regex(
                        """^\s*(\d+(?:[.,]\d+)?)\s*(кал|ккал|kcal)\b""",
                        RegexOption.IGNORE_CASE
                    ).find(p)?.let { m ->
                        val kcal = m.groupValues[1].replace(',', '.').toFloat()
                        workouts += Workout(
                            instant = date,
                            exercise = ex,
                            set = 1,
                            rep = 1,
                            value = kcal,
                            valueType = ValueType.Calories
                        )
                        p = p.substring(m.range.last + 1).trimStart(' ', ',', ';')
                        consumed = true
                    }
                }
            }
            i++
            return@run
        }
    }

    return workouts
}