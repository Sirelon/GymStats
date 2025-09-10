package com.sirelon.gymstats.data

import kotlinx.datetime.LocalDate

data class Exercise(val name: String)

enum class ValueType {
    Meters,
    Kilograms,
    Calories,
    Repeats,
}

data class Workout(
    val instant: LocalDate,
    val exercise: Exercise,
    val set: Int,          // 1-based index within this exercise+date line
    val rep: Int,          // repetitions (or repeats for distance/calories)
    val value: Float,      // weight (kg), distance (m), or calories
    val valueType: ValueType,
    val note: String? = null
)