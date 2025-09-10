package com.sirelon.gymstats

interface Platform {
    val name: String
}

expect fun getPlatform(): Platform