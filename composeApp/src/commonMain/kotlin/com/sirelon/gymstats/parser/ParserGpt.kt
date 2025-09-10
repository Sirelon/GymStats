package com.sirelon.gymstats.parser

import com.sirelon.gymstats.data.Exercise
import com.sirelon.gymstats.data.ValueType
import com.sirelon.gymstats.data.Workout
import kotlinx.datetime.LocalDate
import kotlinx.datetime.format.*

// ---------- small utilities (no heavy regex) ----------
private fun normalizeX(s: String) =
    s.replace('×', 'x').replace('Х', 'x').replace('х', 'x').replace('X', 'x')

private val dateLineRe = Regex("""^\s*\d{2}\.\d{2}\.\d{2}\s*$""")

private fun trimPunct(s: String) = s.trim().trimEnd('.', ';').trim()
private fun toFloatSafe(s: String) = s.replace(',', '.').toFloatOrNull()
private fun toIntSafe(s: String) = s.trim().toIntOrNull()

// ---------- tokenization (simple) ----------
private enum class TokType { NUM, ID, SEP, UNIT_KG, UNIT_M, UNIT_KCAL }
private data class Tok(val type: TokType, val text: String)

private fun tokenize(s0: String): List<Tok> {
    val s = normalizeX(s0).trim()
    val out = ArrayList<Tok>(16)
    var i = 0
    fun isSpace(c: Char) = c == ' ' || c == '\t'
    fun isDigit(c: Char) = c in '0'..'9'
    fun isLetter(c: Char) = c.isLetter() || c == '’' || c == '\'' || c == '”' || c == '″'

    while (i < s.length) {
        val c = s[i]
        when {
            isSpace(c) -> i++
            c == ';' || c == ',' || c == ':' || c == '-' || c == 'x' -> {
                out += Tok(TokType.SEP, c.toString()); i++
            }
            isDigit(c) -> {
                val start = i
                var hasDot = false
                while (i < s.length && (isDigit(s[i]) || s[i] == '.' || s[i] == ',')) {
                    if (s[i] == '.' || s[i] == ',') hasDot = true
                    i++
                }
                out += Tok(TokType.NUM, s.substring(start, i))
                // attach trailing unit stuck to number (e.g., "500м", "28kg")
                val unitStart = i
                while (i < s.length && isLetter(s[i])) i++
                if (i > unitStart) {
                    val unit = s.substring(unitStart, i).lowercase()
                    when {
                        unit.startsWith("кг") || unit == "kg" -> out += Tok(TokType.UNIT_KG, unit)
                        unit.startsWith("м") -> out += Tok(TokType.UNIT_M, unit)
                        unit.contains("кал") || unit == "kcal" -> out += Tok(TokType.UNIT_KCAL, unit)
                        else -> out += Tok(TokType.ID, s.substring(unitStart, i))
                    }
                }
            }
            else -> {
                val start = i
                while (i < s.length && !isSpace(s[i]) && !",;:-x".contains(s[i])) i++
                val word = s.substring(start, i)
                val lw = word.lowercase()
                when {
                    lw == "кг" || lw == "kg" -> out += Tok(TokType.UNIT_KG, word)
                    lw == "калорій" || lw == "ккал" || lw == "kcal" -> out += Tok(TokType.UNIT_KCAL, word)
                    lw == "м" -> out += Tok(TokType.UNIT_M, word)
                    else -> out += Tok(TokType.ID, word)
                }
            }
        }
    }
    return out
}

private class Cursor(private val toks: List<Tok>) {
    var i = 0
    fun peek(): Tok? = if (i < toks.size) toks[i] else null
    fun take(): Tok? = peek()?.also { i++ }
    fun takeIf(type: TokType): Tok? = if (peek()?.type == type) take() else null
    fun skipSeps(vararg syms: String) {
        while (true) {
            val p = peek() ?: break
            if (p.type == TokType.SEP && (syms.isEmpty() || syms.contains(p.text))) i++ else break
        }
    }
    fun remainingText(): String = toks.drop(i).joinToString(" ") { it.text }
}

// ---------- high-level parse helpers ----------
private fun parseDistanceSxR(toks: List<Tok>): Pair<Int /*reps*/, Float /*meters*/>? {
    // Expect: NUM (reps) SEP 'x' NUM (meters) UNIT_M
    val c = Cursor(toks)
    val reps = c.takeIf(TokType.NUM)?.text?.let(::toIntSafe) ?: return null
    c.skipSeps("x")
    val metersNum = c.takeIf(TokType.NUM)?.text?.let(::toFloatSafe) ?: return null
    val mUnit = c.takeIf(TokType.UNIT_M) ?: return null
    return reps!! to metersNum!!
}

private fun parseCaloriesLine(toks: List<Tok>): Float? {
    // Expect: NUM UNIT_KCAL
    val c = Cursor(toks)
    val n = c.takeIf(TokType.NUM)?.text?.let(::toFloatSafe) ?: return null
    return if (c.takeIf(TokType.UNIT_KCAL) != null) n else null
}

private fun parseWeightThenReps(toks: List<Tok>): List<Pair<Int /*rep*/, Float /*kg*/>> {
    // Supports:
    //  - W UNIT_KG NUM(,NUM,NUM)
    //  - W x R (, r2, r3)
    //  - W x S x R  -> expands into S items each with rep=R
    val res = mutableListOf<Pair<Int, Float>>()
    val c = Cursor(toks)
    var lastW: Float? = null

    fun consumeRepList(weight: Float) {
        var captured = false
        while (true) {
            c.skipSeps(",", " ")
            val n = c.takeIf(TokType.NUM)?.text?.let(::toIntSafe) ?: break
            res += (n!! to weight); captured = true
        }
        if (!captured) return
    }

    loop@ while (true) {
        c.skipSeps(",", " ")
        val w = c.takeIf(TokType.NUM)?.text?.let(::toFloatSafe) ?: break
        val kgPresent = if (c.takeIf(TokType.UNIT_KG) != null) true else false
        lastW = w!!

        // Try W x S x R
        c.skipSeps(",", " ", "x")
        val maybeS = c.takeIf(TokType.NUM)?.text?.let(::toIntSafe)
        if (maybeS != null) {
            c.skipSeps(",", " ", "x")
            val maybeR = c.takeIf(TokType.NUM)?.text?.let(::toIntSafe)
            if (maybeR != null) {
                repeat(maybeS!!) { res += (maybeR!! to lastW!!) }
                continue@loop
            } else {
                // fallback: W x R, followed by optional ,r2,r3
                val r1 = maybeS!!
                res += (r1 to lastW!!)
                consumeRepList(lastW!!)
                continue@loop
            }
        }

        // Or: W <space> rep list
        consumeRepList(lastW!!)
    }

    // Also handle: no new W, but trailing rep list continuing prev weight
    if (lastW != null && res.isEmpty()) {
        consumeRepList(lastW!!)
    }

    return res
}

// ---------- main parser ----------
fun parseWorkouts1(text: String): List<Workout> {
    val workouts = mutableListOf<Workout>()
    val lines = text.lines().map { normalizeX(it).trim() }
    var currentDate: LocalDate? = null
    var idx = 0

    fun nextNonBlank(from: Int): Int? {
        var j = from
        while (j < lines.size) {
            if (lines[j].isNotBlank()) return j
            j++
        }
        return null
    }

    while (idx < lines.size) {
        val raw = lines[idx]
        if (raw.isBlank()) { idx++; continue }

        // Date
        if (isDateLine(raw)) {
            currentDate = parseDate(raw); idx++; continue
        }
        val date = currentDate ?: run { idx++; continue }

        // EMOM / ЕМОМ
        run {
            val lower = raw.lowercase()
            val startsEmom = lower.startsWith("emom") || lower.startsWith("емом")
            if (startsEmom) {
                val toks = tokenize(raw)
                val c = Cursor(toks)
                val first = c.take() // EMOM token (ID)
                // duration minutes (NUM) optional "'"
                val minTok = c.takeIf(TokType.NUM) ?: return@run
                val duration = minTok.text
                // optional minute symbol as ID
                if (c.peek()?.type == TokType.ID && (c.peek()!!.text.contains("'") || c.peek()!!.text.contains("’"))) {
                    c.take()
                }
                // rep
                val repTok = c.takeIf(TokType.NUM) ?: return@run
                val rep = toIntSafe(repTok.text) ?: return@run
                // exercise name = accumulate IDs until weight
                val nameParts = mutableListOf<String>()
                while (true) {
                    val p = c.peek() ?: break
                    if (p.type == TokType.NUM || p.type == TokType.UNIT_KG) break
                    nameParts += c.take()!!.text
                }
                // weight
                val wNumTok = c.takeIf(TokType.NUM) ?: return@run
                val weight = toFloatSafe(wNumTok.text) ?: return@run
                if (c.takeIf(TokType.UNIT_KG) == null) return@run

                // optional next line as note if rest
                val note = nextNonBlank(idx + 1)?.let { j ->
                    val n = lines[j]
                    if (isRestLine(n)) n else null
                }

                val name = "ЕМОМ ${duration}’ ${nameParts.joinToString(" ").ifBlank { "вправа" }}"
                workouts += Workout(
                    instant = date,
                    exercise = Exercise(name.trim()),
                    set = 1,
                    rep = rep,
                    value = weight,
                    valueType = ValueType.Kilograms,
                    note = note
                )
                idx = if (note != null) nextNonBlank(idx + 1)!! + 1 else idx + 1
                return@run
            }
        }

        // Interval block (title ending with ':')
        if (raw.endsWith(":")) {
            val title = trimPunct(raw.removeSuffix(":"))
            var j = idx + 1
            var meters: Float? = null
            var rounds: Int? = null
            var rest: String? = null

            while (j < lines.size && !isDateLine(lines[j]) && !lines[j].endsWith(":")) {
                val ln = trimPunct(lines[j])
                if (ln.isNotBlank()) {
                    if (rest == null && isRestLine(ln)) rest = ln

                    // find first token like "<NUM>м"
                    val t = tokenize(ln)
                    run {
                        var k = 0
                        while (k < t.size - 1) {
                            if (t[k].type == TokType.NUM && t[k + 1].type == TokType.UNIT_M) {
                                meters = toFloatSafe(t[k].text)
                                break
                            }
                            k++
                        }
                    }

                    // rounds like "6 раундів" (we’ll just read first NUM if word looks like rounds)
                    if (rounds == null) {
                        val words = ln.lowercase().split(' ')
                        val num = words.firstOrNull { it.any(Char::isDigit) }?.filter { it.isDigit() }?.toIntOrNull()
                        if (num != null) {
                            if (words.any { w -> w.startsWith("раунд") || w.startsWith("круг") || w.startsWith("кол") || w.startsWith("кіл") }) {
                                rounds = num
                            }
                        }
                    }
                }
                val next = lines.getOrNull(j + 1) ?: break
                if (isDateLine(next) || next.endsWith(":")) { j++; break }
                j++
            }

            if (meters != null && rounds != null) {
                workouts += Workout(
                    instant = date,
                    exercise = Exercise(title),
                    set = rounds!!,
                    rep = 1,
                    value = meters!!,
                    valueType = ValueType.Meters,
                    note = rest
                )
            }
            idx = j
            continue
        }

        // Single-line: "<name> + tail"
        run {
            // split name at first numeric
            val line = raw
            var split = line.indexOfFirst { it.isDigit() }
            val (name, tail) = if (split >= 0) line.substring(0, split).trim() to line.substring(split).trim()
            else line to ""
            val ex = Exercise(name.ifBlank { "Невідома вправа" })

            if (tail.isEmpty()) { idx++; return@run }

            val toks = tokenize(tail)

            // a) distance like "3x500м" or "1x1000м"
            parseDistanceSxR(toks)?.let { (reps, m) ->
                workouts += Workout(
                    date,
                    ex,
                    set = 1,
                    rep = reps,
                    value = m,
                    valueType = ValueType.Meters,
                    note = null
                )
                idx++; return@run
            }

            // b) pure calories like "50 калорій"
            parseCaloriesLine(toks)?.let { kcal ->
                workouts += Workout(
                    date,
                    ex,
                    set = 1,
                    rep = 1,
                    value = kcal,
                    valueType = ValueType.Calories,
                    note = null
                )
                idx++; return@run
            }

            // c) weight + reps patterns (including "W x S x R", "W x R, r2, r3", "W 10,8,7")
            val perSet = parseWeightThenReps(toks)
            if (perSet.isNotEmpty()) {
                perSet.forEachIndexed { index, (rep, kg) ->
                    workouts += Workout(
                        date,
                        ex,
                        set = index + 1,
                        rep = rep,
                        value = kg,
                        valueType = ValueType.Kilograms,
                        note = null
                    )
                }
            }
            idx++
        }
    }

    return workouts
}