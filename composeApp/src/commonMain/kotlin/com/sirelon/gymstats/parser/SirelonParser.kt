package com.sirelon.gymstats.parser

import com.sirelon.gymstats.data.Exercise
import com.sirelon.gymstats.data.ValueType
import com.sirelon.gymstats.data.Workout
import kotlinx.datetime.LocalDate

class SirelonParser(
    private val debugLogging: Boolean = true
) {
    data class UnparsedCase(
        val date: LocalDate?,
        val originalLine: String,
        val reason: String,
        val detail: String? = null
    )

    private val _unparsed = mutableListOf<UnparsedCase>()
    fun unparsedCases(): List<UnparsedCase> = _unparsed.toList()

    private fun logUnparsed(date: LocalDate?, line: String, reason: String, detail: String? = null) {
        _unparsed += UnparsedCase(date, line, reason, detail)
        if (debugLogging) {
            val prefix = date?.toString() ?: "no-date"
            println("[PARSE:MISS][$prefix] $reason | line='$line'${detail?.let { " | detail=$it" } ?: ""}")
        }
    }

    fun parse(input: String): List<Workout> {
        // normalize x-variants and units on the WHOLE input
        val rawLines = input.lines().map { normalizeUnits(normalizeMultipliers(it)).trim() }
        val lines = rawLines.filter { it.isNotEmpty() || isDateLine(it) }

        val out = mutableListOf<Workout>()
        var date: LocalDate? = null

        lines.forEach { line ->
            when {
                isDateLine(line) -> date = parseDate(line)
                date != null     -> {
                    val added = parseContentLine(line, date!!)
                    if (added.isEmpty() && line.isNotBlank() && !line.endsWith(":")) {
                        logUnparsed(date, line, "No variant matched")
                    }
                    out += added
                }
                else -> if (line.isNotBlank()) logUnparsed(null, line, "Content before first date")
            }
        }

        if (debugLogging && _unparsed.isNotEmpty()) {
            println("---- PARSER SUMMARY: ${_unparsed.size} unparsed case(s) ----")
        }
        return out
    }

    // ─────────────────────────────────────────────────────────────────────────────
    // Router (order matters)
    // ─────────────────────────────────────────────────────────────────────────────
    private fun parseContentLine(line: String, date: LocalDate): List<Workout> {
        val normalized = normalizeUnits(line.removeSuffix(";").removeSuffix(".")).trim()
        if (normalized.isBlank()) return emptyList()

        val (name, tailRaw) = splitNameAndRest(normalized)
        val exercise = Exercise(name.ifBlank { normalized })
        val tail = tailRaw.trim()
        if (tail.isBlank()) {
            logUnparsed(date, line, "No numeric tail after exercise name", "name='$name'")
            return emptyList()
        }

        // Most specific → most general
        parseMetersList(exercise, date, tail, line)?.let { return it }
        parseMeters_SxM(exercise, date, tail, line)?.let { return it }            // "3x500m"
        parseCalories(exercise, date, tail, line)?.let { return it }              // "100 kcal"
        parseMeters(exercise, date, tail, line)?.let { return it }                // "1000m"

        parsePairDumbbell_Wkg_SxR(exercise, date, tail, line)?.let { return it }  // "2x32.5kg 4x8"
        parseWeightWithNote_Wkg_SxR(exercise, date, tail, line)?.let { return it }// "+15kg note 4x5"
        parseWeightPrefix_RepsAndList(exercise, date, tail, line)?.let { return it } // "70kg 10,5,3,4" / "8kg 4x20"

        parseImplicitKgCarryover(exercise, date, tail, line)?.let { return it }   // "30x10, 40x10,7,5,5,4"
        parseWeight_WxSxR(exercise, date, tail, line)?.let { return it }          // "40x3x8"
        parseMixedImplicitKgList(exercise, date, tail, line)?.let { return it }   // legacy mixed

        return emptyList()
    }

    // ─────────────────────────────────────────────────────────────────────────────
    // Variants
    // ─────────────────────────────────────────────────────────────────────────────
    // "Гребля 1000м, 500м"
    private fun parseMetersList(
        exercise: Exercise,
        date: LocalDate,
        tail: String,
        fullLine: String
    ): List<Workout>? {
        if (!tail.contains(",")) return null
        val segments = tail.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        if (segments.isEmpty()) return null

        val out = mutableListOf<Workout>()
        var nextSetIdx = 1

        for (seg in segments) {
            val m = Regex("""^\s*(\d+(?:[.,]\d+)?)\s*m\b\s*$""", RegexOption.IGNORE_CASE).find(seg)
            if (m != null) {
                val v = m.groupValues[1].replace(',', '.').toFloatOrNull()
                if (v != null) {
                    out += Workout(date, exercise, set = nextSetIdx++, rep = 1, value = v, valueType = ValueType.Meters, note = null)
                } else {
                    logUnparsed(date, fullLine, "Meters list: invalid number", "segment='$seg'")
                }
            } else {
                logUnparsed(date, fullLine, "Meters list: no match", "segment='$seg'")
            }
        }
        return if (out.isEmpty()) null else out
    }

    // "Гребля 3x500м" → normalized to "3x500m"
    private fun parseMeters_SxM(
        exercise: Exercise,
        date: LocalDate,
        tail: String,
        fullLine: String
    ): List<Workout>? {
        val m = Regex("""^\s*(\d+)\s*x\s*(\d+(?:[.,]\d+)?)\s*[mм]\b\s*$""", RegexOption.IGNORE_CASE)
            .find(tail) ?: return null
        val reps = m.groupValues[1].toIntOrNull()
        val meters = m.groupValues[2].replace(',', '.').toFloatOrNull()
        if (reps == null || meters == null) {
            logUnparsed(date, fullLine, "Meters SxM: numbers not valid", "tail='$tail'")
            return emptyList()
        }
        return listOf(
            Workout(date, exercise, set = 1, rep = reps, value = meters, valueType = ValueType.Meters, note = null)
        )
    }

    // "Гребля 1000м" → normalized to "1000m"
    private fun parseMeters(exercise: Exercise, date: LocalDate, tail: String, fullLine: String): List<Workout>? {
        val re = Regex("""^\s*(\d+(?:[.,]\d+)?)\s*m\b\s*$""", RegexOption.IGNORE_CASE)
        val m = re.find(tail) ?: return null
        val v = m.groupValues[1].replace(',', '.').toFloatOrNull()
        if (v == null) {
            logUnparsed(date, fullLine, "Invalid meters number", "tail='$tail'")
            return emptyList()
        }
        return listOf(Workout(date, exercise, 1, 1, v, ValueType.Meters, null))
    }

    // "Гребля 100 калорій." → normalized to "100 kcal"
    private fun parseCalories(exercise: Exercise, date: LocalDate, tail: String, fullLine: String): List<Workout>? {
        val re = Regex("""^\s*(\d+(?:[.,]\d+)?)\s*kcal\b\s*$""", RegexOption.IGNORE_CASE)
        val m = re.find(tail) ?: return null
        val v = m.groupValues[1].replace(',', '.').toFloatOrNull()
        if (v == null) {
            logUnparsed(date, fullLine, "Invalid calories number", "tail='$tail'")
            return emptyList()
        }
        return listOf(Workout(date, exercise, 1, 1, v, ValueType.Calories, null))
    }

    // "Жим гантелей 2х32,5kg 4x8" → normalized "2x32,5kg 4x8"
    private fun parsePairDumbbell_Wkg_SxR(exercise: Exercise, date: LocalDate, tail: String, fullLine: String): List<Workout>? {
        val re = Regex("""^\s*(\d+)\s*x\s*(\d+(?:[.,]\d+)?)\s*kg\b\s+(\d+)\s*x\s*(\d+)\s*$""", RegexOption.IGNORE_CASE)
        val m = re.find(tail) ?: return null
        val weight = m.groupValues[2].replace(',', '.').toFloatOrNull()
        val sets = m.groupValues[3].toIntOrNull()
        val reps = m.groupValues[4].toIntOrNull()
        if (weight == null || sets == null || reps == null) {
            logUnparsed(date, fullLine, "Dumbbell not parsed", "tail='$tail'")
            return emptyList()
        }
        return buildList { repeat(sets) { idx -> add(Workout(date, exercise, idx + 1, reps, weight, ValueType.Kilograms, null)) } }
    }

    // "Бруси +15кг червона резина 4х5" → normalized "+15kg червона резина 4x5"
    private fun parseWeightWithNote_Wkg_SxR(exercise: Exercise, date: LocalDate, tail: String, fullLine: String): List<Workout>? {
        val re = Regex("""^\s*\+?\s*(\d+(?:[.,]\d+)?)\s*kg\b\s+(.+?)\s+(\d+)\s*x\s*(\d+)\s*$""", RegexOption.IGNORE_CASE)
        val m = re.find(tail) ?: return null
        val weight = m.groupValues[1].replace(',', '.').toFloatOrNull()
        val note = m.groupValues[2].trim().ifBlank { null }
        val sets = m.groupValues[3].toIntOrNull()
        val reps = m.groupValues[4].toIntOrNull()
        if (weight == null || sets == null || reps == null) {
            logUnparsed(date, fullLine, "Note variant not parsed", "tail='$tail'")
            return emptyList()
        }
        return buildList { repeat(sets) { idx -> add(Workout(date, exercise, idx + 1, reps, weight, ValueType.Kilograms, note)) } }
    }

    // tolerant: "70кг 10,5,3,4" / "8кг 4x20" → normalized to "70kg ..." / "8kg ..."
    private fun parseWeightPrefix_RepsAndList(exercise: Exercise, date: LocalDate, tail: String, fullLine: String): List<Workout>? {
        // find the FIRST "<number> kg"
        val m = Regex("""(\d+(?:[.,]\d+)?)\s*kg\b(.*)""", RegexOption.IGNORE_CASE).find(tail) ?: return null
        val weight = m.groupValues[1].replace(',', '.').toFloatOrNull()
        if (weight == null) {
            logUnparsed(date, fullLine, "Wkg invalid number", "match='${m.groupValues[1]}'")
            return emptyList()
        }
        val rest = m.groupValues[2].trim()
        if (rest.isBlank()) {
            logUnparsed(date, fullLine, "Wkg prefix but no reps", "tail='$tail'")
            return emptyList()
        }

        val out = mutableListOf<Workout>()

        // Single SxR only? e.g., "4x20"
        Regex("""^\s*(\d+)\s*x\s*(\d+)\s*$""").find(rest)?.let { sxr ->
            val sets = sxr.groupValues[1].toIntOrNull()
            val reps = sxr.groupValues[2].toIntOrNull()
            if (sets != null && reps != null) {
                repeat(sets) { idx -> out += Workout(date, exercise, idx + 1, reps, weight, ValueType.Kilograms, null) }
                return out
            }
        }

        // Otherwise: comma list; first may be SxR, others bare reps
        val pieces = rest.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (pieces.isEmpty()) {
            logUnparsed(date, fullLine, "Wkg: empty pieces after weight", "rest='$rest'")
            return emptyList()
        }

        var nextSetIndex = 1
        val first = pieces.first()
        Regex("""^\s*(\d+)\s*x\s*(\d+)\s*$""").find(first)?.let { sxr ->
            val sets = sxr.groupValues[1].toIntOrNull()
            val reps = sxr.groupValues[2].toIntOrNull()
            if (sets == null || reps == null) {
                logUnparsed(date, fullLine, "Wkg: SxR not int", "piece='$first'")
            } else {
                repeat(sets) { idx -> out += Workout(date, exercise, idx + 1, reps, weight, ValueType.Kilograms, null) }
                nextSetIndex = sets + 1
            }
        } ?: run {
            val r = first.toIntOrNull()
            if (r == null) {
                logUnparsed(date, fullLine, "Wkg: first piece not SxR or int reps", "piece='$first'")
            } else {
                out += Workout(date, exercise, 1, r, weight, ValueType.Kilograms, null)
                nextSetIndex = 2
            }
        }

        pieces.drop(1).forEachIndexed { idx, p ->
            p.toIntOrNull()?.let { r ->
                out += Workout(date, exercise, nextSetIndex + idx, r, weight, ValueType.Kilograms, null)
            } ?: logUnparsed(date, fullLine, "Wkg: tail piece not int reps", "piece='$p'")
        }

        return if (out.isEmpty()) null else out
    }

    // "30x10, 40x10,7,5,5,4" (carry last weight across bare reps)
    private fun parseImplicitKgCarryover(exercise: Exercise, date: LocalDate, tail: String, fullLine: String): List<Workout>? {
        if (!tail.contains(',')) return null
        val parts = tail.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null

        val out = mutableListOf<Workout>()
        var currentW: Float? = null
        var nextSetIdx = 1

        fun emitRep(rep: Int) {
            val w = currentW ?: run {
                logUnparsed(date, fullLine, "ImplicitCarry: rep without weight", "rep=$rep"); return
            }
            out += Workout(date, exercise, nextSetIdx++, rep, w, ValueType.Kilograms, null)
        }

        parts.forEachIndexed { idx, seg ->
            // W x S x R (implicit kg)
            Regex("""^\s*(\d+(?:[.,]\d+)?)\s*x\s*(\d+)\s*x\s*(\d+)\s*$""").find(seg)?.let { m ->
                val w = m.groupValues[1].replace(',', '.').toFloatOrNull()
                val sets = m.groupValues[2].toIntOrNull()
                val reps = m.groupValues[3].toIntOrNull()
                if (w == null || sets == null || reps == null) {
                    logUnparsed(date, fullLine, "ImplicitCarry: bad WxSxR", "segment #${idx + 1}='$seg'")
                } else {
                    currentW = w; nextSetIdx = 1
                    repeat(sets) { s -> out += Workout(date, exercise, s + 1, reps, w, ValueType.Kilograms, null) }
                    nextSetIdx = sets + 1
                }
                return@forEachIndexed
            }
            // W x R
            Regex("""^\s*(\d+(?:[.,]\d+)?)\s*x\s*(\d+)\s*$""").find(seg)?.let { m ->
                val w = m.groupValues[1].replace(',', '.').toFloatOrNull()
                val reps = m.groupValues[2].toIntOrNull()
                if (w == null || reps == null) {
                    logUnparsed(date, fullLine, "ImplicitCarry: bad WxR", "segment #${idx + 1}='$seg'")
                } else {
                    currentW = w; nextSetIdx = 1
                    out += Workout(date, exercise, 1, reps, w, ValueType.Kilograms, null)
                    nextSetIdx = 2
                }
                return@forEachIndexed
            }
            // bare reps
            seg.toIntOrNull()?.let { r -> emitRep(r) } ?: logUnparsed(date, fullLine, "ImplicitCarry: unknown segment", "segment #${idx + 1}='$seg'")
        }

        return if (out.isEmpty()) null else out
    }

    // "40x3x8" (implicit kg)
    private fun parseWeight_WxSxR(exercise: Exercise, date: LocalDate, tail: String, fullLine: String): List<Workout>? {
        val m = Regex("""^\s*(\d+(?:[.,]\d+)?)\s*x\s*(\d+)\s*x\s*(\d+)\s*$""").find(tail) ?: return null
        val w = m.groupValues[1].replace(',', '.').toFloatOrNull()
        val sets = m.groupValues[2].toIntOrNull()
        val reps = m.groupValues[3].toIntOrNull()
        if (w == null || sets == null || reps == null) return null
        return buildList { repeat(sets) { idx -> add(Workout(date, exercise, idx + 1, reps, w, ValueType.Kilograms, null)) } }
    }

    // Legacy: each segment self-contained, no carry-over
    private fun parseMixedImplicitKgList(exercise: Exercise, date: LocalDate, tail: String, fullLine: String): List<Workout>? {
        if (!tail.contains(',')) return null
        val segments = tail.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (segments.isEmpty()) return null
        val out = mutableListOf<Workout>()
        for (seg in segments) {
            Regex("""^\s*(\d+(?:[.,]\d+)?)\s*x\s*(\d+)\s*$""").find(seg)?.let { m ->
                val w = m.groupValues[1].replace(',', '.').toFloatOrNull()
                val reps = m.groupValues[2].toIntOrNull()
                if (w != null && reps != null) out += Workout(date, exercise, 1, reps, w, ValueType.Kilograms, null)
                else logUnparsed(date, fullLine, "Mixed: bad segment", "segment='$seg'")
            } ?: logUnparsed(date, fullLine, "Mixed: unknown segment", "segment='$seg'")
        }
        return if (out.isEmpty()) null else out
    }

    // ─────────────────────────────────────────────────────────────────────────────
    // Normalization helpers (units → ASCII)
    // ─────────────────────────────────────────────────────────────────────────────
    private fun normalizeUnits(s0: String): String {
        var s = s0
        // normalize odd spaces
        s = s.replace('\u00A0', ' ').replace('\u2009', ' ').replace('\u202F', ' ')

        // unify kg: Cyrillic/Latin → "kg"
        s = s.replace(Regex("[кК][гГ]"), "kg")
        s = s.replace(Regex("\\b[Kk][Gg]\\b"), "kg")

        // unify meters: Cyrillic/Latin → "m"
        // standalone "м" → "m"
        s = s.replace(Regex("\\b[мМ]\\b"), "m")
        // stuck to number: "500м" or "500 м" → "500m"
        s = s.replace(Regex("([0-9])\\s*[мМ]\\b"), "$1m")
        // normalize spaced latin too: "500 m" → "500m"
        s = s.replace(Regex("([0-9])\\s*m\\b", RegexOption.IGNORE_CASE), "$1m")

        // calories: → "kcal"
        s = s.replace(Regex("(?i)калор(ій|ії|и|ия)?"), "kcal")
        s = s.replace(Regex("(?i)ккал"), "kcal")
        s = s.replace(Regex("(?i)kcal"), "kcal")

        // IMPORTANT: do NOT convert decimal commas here!
        // We'll handle 32,5 → 32.5 during numeric parsing with replace(',', '.')

        return s
    }
}