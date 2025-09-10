package com.sirelon.gymstats.parser

import com.sirelon.gymstats.data.Exercise
import com.sirelon.gymstats.data.ValueType
import com.sirelon.gymstats.data.Workout
import kotlinx.datetime.LocalDate

class WorkoutParser {

    fun parseWorkouts(input: String): List<Workout> {
        val workouts = mutableListOf<Workout>()
        val lines = input.trim().split('\n').map { it.trim() }.filter { it.isNotEmpty() }

        var currentDate: LocalDate? = null
        var i = 0

        while (i < lines.size) {
            val line = lines[i]

            when {
                isDateLine(line) -> {
                    currentDate = parseDate(line)
                    i++
                }
                isMultiLineExercise(lines, i) && currentDate != null -> {
                    val (parsedWorkouts, nextIndex) = parseMultiLineExercise(lines, i, currentDate)
                    workouts.addAll(parsedWorkouts)
                    i = nextIndex
                }
                isExerciseLine(line) && currentDate != null -> {
                    workouts.addAll(parseExerciseLine(line, currentDate))
                    i++
                }
                else -> i++
            }
        }

        return workouts
    }

    private fun isDateLine(line: String): Boolean {
        return line.matches(Regex("""\d{1,2}\.\d{1,2}\.\d{2}"""))
    }

    private fun parseDate(line: String): LocalDate {
        val parts = line.split('.')
        val day = parts[0].toInt()
        val month = parts[1].toInt()
        val year = 2000 + parts[2].toInt()

        return LocalDate(year, month, day)
    }

    private fun isExerciseLine(line: String): Boolean {
        return line.isNotEmpty() && !isDateLine(line) && (line.contains(Regex("""\d""")) || line.contains(":"))
    }

    private fun isMultiLineExercise(lines: List<String>, startIndex: Int): Boolean {
        if (startIndex >= lines.size) return false
        val line = lines[startIndex]

        // Check for interval training pattern
        return line.contains(":") && !line.contains("х") && !line.contains("кг") && !line.contains("м") && !line.contains("калорій")
    }

    private fun parseMultiLineExercise(lines: List<String>, startIndex: Int, date: LocalDate): Pair<List<Workout>, Int> {
        val workouts = mutableListOf<Workout>()
        var currentIndex = startIndex
        val exerciseName = lines[currentIndex].removeSuffix(":").trim()
        currentIndex++

        val notes = mutableListOf<String>()
        var sets = 1
        var reps = 1
        var value = 0f
        var valueType = ValueType.Kilograms

        // Parse following lines until we hit an empty line or new exercise
        while (currentIndex < lines.size &&
            lines[currentIndex].isNotEmpty() &&
            !isDateLine(lines[currentIndex]) &&
            !isStandardExerciseLine(lines[currentIndex])) {

            val line = lines[currentIndex].trim()

            when {
                // Pattern: "500м - робота;"
                line.matches(Regex("""\d+м\s*-.*""")) -> {
                    val distanceMatch = Regex("""(\d+)м""").find(line)
                    if (distanceMatch != null) {
                        value = distanceMatch.groupValues[1].toFloat()
                        valueType = ValueType.Meters
                    }
                    notes.add(line)
                }
                // Pattern: "6 раундів."
                line.matches(Regex("""\d+\s+раундів?\.?""")) -> {
                    val roundsMatch = Regex("""(\d+)""").find(line)
                    if (roundsMatch != null) {
                        sets = roundsMatch.groupValues[1].toInt()
                    }
                }
                // Any other descriptive line
                else -> {
                    notes.add(line)
                }
            }
            currentIndex++
        }

        workouts.add(
            Workout(
                instant = date,
                exercise = Exercise(exerciseName),
                set = sets,
                rep = reps,
                value = value,
                valueType = valueType,
                note = notes.joinToString("; ").takeIf { it.isNotEmpty() }
            )
        )

        return Pair(workouts, currentIndex)
    }

    private fun isStandardExerciseLine(line: String): Boolean {
        return line.contains("х") || line.contains("кг") || line.contains("м") || line.contains("калорій")
    }

    private fun parseExerciseLine(line: String, date: LocalDate): List<Workout> {
        val workouts = mutableListOf<Workout>()

        // Remove trailing semicolon if present
        val cleanLine = line.removeSuffix(";").trim()

        when {
            // Pattern: "ЕМОМ 10' 12 свінг 28kg"
            cleanLine.matches(Regex(""".*ЕМОМ.*\d+.*kg.*""")) -> {
                workouts.addAll(parseEMOMPattern(cleanLine, date))
            }
            // Pattern: "Гребля 3х500м"
            cleanLine.matches(Regex(""".*\s+\d+х\d+м.*""")) -> {
                workouts.addAll(parseRowingPattern(cleanLine, date))
            }
            // Pattern: "Гребля 50 калорій"
            cleanLine.contains("калорій") -> {
                workouts.addAll(parseCaloriesPattern(cleanLine, date))
            }
            // Pattern: "Гребля 1х1000м"
            cleanLine.matches(Regex(""".*\s+\d+х\d+м""")) -> {
                workouts.addAll(parseSimpleRowingPattern(cleanLine, date))
            }
            // Pattern: "Тяга к поясу гири 8кг 4х20"
            cleanLine.matches(Regex(""".*\d+кг\s+\d+х\d+.*""")) -> {
                workouts.addAll(parseWeightSetPattern(cleanLine, date))
            }
            // Pattern: "Жим лежачи 30х10, 40х10,7,5,5,4"
            cleanLine.contains("х") && (cleanLine.contains(",") || cleanLine.contains(";")) -> {
                workouts.addAll(parseComplexWeightPattern(cleanLine, date))
            }
            // Pattern: "Тяга вертикальна 34х2х15; 13,12"
            cleanLine.matches(Regex(""".*\d+х\d+х\d+.*""")) -> {
                workouts.addAll(parseVerticalPattern(cleanLine, date))
            }
            // Pattern: "Біцепс 15х4х10" or "Сіт-ап прес 4х15; 15,15,15,11"
            else -> {
                workouts.addAll(parseGeneralPattern(cleanLine, date))
            }
        }

        return workouts
    }

    private fun parseEMOMPattern(line: String, date: LocalDate): List<Workout> {
        // Pattern: "ЕМОМ 10' 12 свінг 28kg"
        val regex = Regex("""(.+?)\s+(\d+)\s+.*?(\d+)kg(.*)""")
        val match = regex.find(line)

        return if (match != null) {
            val exerciseName = match.groupValues[1].trim()
            val reps = match.groupValues[2].toInt()
            val weight = match.groupValues[3].toFloat()
            val note = match.groupValues[4].trim().takeIf { it.isNotEmpty() }

            listOf(
                Workout(
                    instant = date,
                    exercise = Exercise(exerciseName),
                    set = 1,
                    rep = reps,
                    value = weight,
                    valueType = ValueType.Kilograms,
                    note = note
                )
            )
        } else emptyList()
    }

    private fun parseRowingPattern(line: String, date: LocalDate): List<Workout> {
        val regex = Regex("""(.+?)\s+(\d+)х(\d+)м""")
        val match = regex.find(line)

        return if (match != null) {
            val exerciseName = match.groupValues[1].trim()
            val sets = match.groupValues[2].toInt()
            val distance = match.groupValues[3].toFloat()

            (1..sets).map { setNumber ->
                Workout(
                    instant = date,
                    exercise = Exercise(exerciseName),
                    set = setNumber,
                    rep = 1,
                    value = distance,
                    valueType = ValueType.Meters,
                    note = null
                )
            }
        } else emptyList()
    }

    private fun parseSimpleRowingPattern(line: String, date: LocalDate): List<Workout> {
        val regex = Regex("""(.+?)\s+(\d+)х(\d+)м""")
        val match = regex.find(line)

        return if (match != null) {
            val exerciseName = match.groupValues[1].trim()
            val reps = match.groupValues[2].toInt()
            val distance = match.groupValues[3].toFloat()

            listOf(
                Workout(
                    instant = date,
                    exercise = Exercise(exerciseName),
                    set = 1,
                    rep = reps,
                    value = distance,
                    valueType = ValueType.Meters,
                    note = null
                )
            )
        } else emptyList()
    }

    private fun parseCaloriesPattern(line: String, date: LocalDate): List<Workout> {
        val regex = Regex("""(.+?)\s+(\d+)\s+калорій""")
        val match = regex.find(line)

        return if (match != null) {
            val exerciseName = match.groupValues[1].trim()
            val calories = match.groupValues[2].toFloat()

            listOf(
                Workout(
                    instant = date,
                    exercise = Exercise(exerciseName),
                    set = 1,
                    rep = 1,
                    value = calories,
                    valueType = ValueType.Calories,
                    note = null
                )
            )
        } else emptyList()
    }

    private fun parseWeightSetPattern(line: String, date: LocalDate): List<Workout> {
        val regex = Regex("""(.+?)\s+(\d+)кг\s+(\d+)х(\d+)""")
        val match = regex.find(line)

        return if (match != null) {
            val exerciseName = match.groupValues[1].trim()
            val weight = match.groupValues[2].toFloat()
            val sets = match.groupValues[3].toInt()
            val reps = match.groupValues[4].toInt()

            (1..sets).map { setNumber ->
                Workout(
                    instant = date,
                    exercise = Exercise(exerciseName),
                    set = setNumber,
                    rep = reps,
                    value = weight,
                    valueType = ValueType.Kilograms,
                    note = null
                )
            }
        } else emptyList()
    }

    private fun parseComplexWeightPattern(line: String, date: LocalDate): List<Workout> {
        val workouts = mutableListOf<Workout>()

        // Find the first weight x reps pattern to extract exercise name correctly
        val firstWeightPattern = Regex("""^(.+?)\s+(\d+х\d+.*)""")
        val firstWeightMatch = firstWeightPattern.find(line)

        if (firstWeightMatch == null) return emptyList()

        val exerciseName = firstWeightMatch.groupValues[1].trim()
        val weightRepsString = firstWeightMatch.groupValues[2]

        // Split by semicolon and comma to get different weight/rep combinations
        val parts = weightRepsString.split(";", ",").map { it.trim() }.filter { it.isNotEmpty() }
        var setNumber = 1
        var currentWeight: Float? = null

        for (part in parts) {
            when {
                // Pattern like "30х10" - weight x reps
                part.matches(Regex("""\d+х\d+$""")) -> {
                    val weightReps = part.split("х")
                    currentWeight = weightReps[0].toFloat()
                    val reps = weightReps[1].toInt()

                    workouts.add(
                        Workout(
                            instant = date,
                            exercise = Exercise(exerciseName),
                            set = setNumber++,
                            rep = reps,
                            value = currentWeight,
                            valueType = ValueType.Kilograms,
                            note = null
                        )
                    )
                }
                // Pattern like "40х10,7,5,5,4" - weight x first_reps, then just reps
                part.contains("х") -> {
                    val mainSplit = part.split("х", limit = 2)
                    if (mainSplit.size >= 2) {
                        try {
                            currentWeight = mainSplit[0].trim().toFloat()
                            val repsString = mainSplit[1]

                            // Split the reps by comma
                            val repsList = repsString.split(",").map { it.trim().toInt() }

                            for (reps in repsList) {
                                workouts.add(
                                    Workout(
                                        instant = date,
                                        exercise = Exercise(exerciseName),
                                        set = setNumber++,
                                        rep = reps,
                                        value = currentWeight!!,
                                        valueType = ValueType.Kilograms,
                                        note = null
                                    )
                                )
                            }
                        } catch (e: NumberFormatException) {
                            // Skip this part if we can't parse the weight
                            continue
                        }
                    }
                }
                // Just a number - assume it's reps with previous weight
                part.matches(Regex("""\d+""")) && currentWeight != null -> {
                    val reps = part.toInt()
                    workouts.add(
                        Workout(
                            instant = date,
                            exercise = Exercise(exerciseName),
                            set = setNumber++,
                            rep = reps,
                            value = currentWeight,
                            valueType = ValueType.Kilograms,
                            note = null
                        )
                    )
                }
            }
        }

        return workouts
    }

    private fun parseVerticalPattern(line: String, date: LocalDate): List<Workout> {
        val workouts = mutableListOf<Workout>()

        // Extract exercise name and main pattern
        val parts = line.split(";").map { it.trim() }
        val mainPart = parts[0]

        val regex = Regex("""(.+?)\s+(\d+)х(\d+)х(\d+)""")
        val match = regex.find(mainPart)

        if (match != null) {
            val exerciseName = match.groupValues[1].trim()
            val weight = match.groupValues[2].toFloat()
            val sets = match.groupValues[3].toInt()
            val reps = match.groupValues[4].toInt()

            var setNumber = 1

            // Add main sets
            (1..sets).forEach { _ ->
                workouts.add(
                    Workout(
                        instant = date,
                        exercise = Exercise(exerciseName),
                        set = setNumber++,
                        rep = reps,
                        value = weight,
                        valueType = ValueType.Kilograms,
                        note = null
                    )
                )
            }

            // Add additional reps if present (each as separate set)
            if (parts.size > 1) {
                val additionalReps = parts[1].split(",").map { it.trim().toInt() }
                additionalReps.forEach { reps ->
                    workouts.add(
                        Workout(
                            instant = date,
                            exercise = Exercise(exerciseName),
                            set = setNumber++,
                            rep = reps,
                            value = weight,
                            valueType = ValueType.Kilograms,
                            note = null
                        )
                    )
                }
            }
        }

        return workouts
    }

    private fun parseGeneralPattern(line: String, date: LocalDate): List<Workout> {
        val workouts = mutableListOf<Workout>()

        // Try to handle patterns like "Біцепс 15х4х10" or "Сіт-ап прес 4х15; 15,15,15,11"
        val parts = line.split(";").map { it.trim() }
        val mainPart = parts[0]

        when {
            // Pattern: "weight х sets х reps"
            mainPart.matches(Regex(""".*\d+х\d+х\d+.*""")) -> {
                val regex = Regex("""(.+?)\s+(\d+)х(\d+)х(\d+)""")
                val match = regex.find(mainPart)

                if (match != null) {
                    val exerciseName = match.groupValues[1].trim()
                    val weight = match.groupValues[2].toFloat()
                    val sets = match.groupValues[3].toInt()
                    val reps = match.groupValues[4].toInt()

                    var setNumber = 1
                    (1..sets).forEach { _ ->
                        workouts.add(
                            Workout(
                                instant = date,
                                exercise = Exercise(exerciseName),
                                set = setNumber++,
                                rep = reps,
                                value = weight,
                                valueType = ValueType.Kilograms,
                                note = null
                            )
                        )
                    }

                    // Handle additional reps if present (each as separate set)
                    if (parts.size > 1) {
                        val exerciseName = workouts.first().exercise.name
                        val weight = workouts.first().value

                        val additionalReps = parts[1].split(",").map { it.trim().toInt() }
                        additionalReps.forEach { reps ->
                            workouts.add(
                                Workout(
                                    instant = date,
                                    exercise = Exercise(exerciseName),
                                    set = setNumber++,
                                    rep = reps,
                                    value = weight,
                                    valueType = ValueType.Kilograms,
                                    note = null
                                )
                            )
                        }
                    }
                }
            }
            // Pattern: "sets х reps" (no weight)
            mainPart.matches(Regex(""".*\d+х\d+.*""")) -> {
                val regex = Regex("""(.+?)\s+(\d+)х(\d+)""")
                val match = regex.find(mainPart)

                if (match != null) {
                    val exerciseName = match.groupValues[1].trim()
                    val sets = match.groupValues[2].toInt()
                    val reps = match.groupValues[3].toInt()

                    var setNumber = 1
                    (1..sets).forEach { _ ->
                        workouts.add(
                            Workout(
                                instant = date,
                                exercise = Exercise(exerciseName),
                                set = setNumber++,
                                rep = reps,
                                value = 0f, // No weight specified
                                valueType = ValueType.Kilograms,
                                note = null
                            )
                        )
                    }

                    // Handle additional reps if present (each as separate set)
                    if (parts.size > 1) {
                        val exerciseName = workouts.first().exercise.name

                        val additionalReps = parts[1].split(",").map { it.trim().toInt() }
                        additionalReps.forEach { reps ->
                            workouts.add(
                                Workout(
                                    instant = date,
                                    exercise = Exercise(exerciseName),
                                    set = setNumber++,
                                    rep = reps,
                                    value = 0f,
                                    valueType = ValueType.Kilograms,
                                    note = null
                                )
                            )
                        }
                    }
                }
            }
        }

        return workouts
    }
}