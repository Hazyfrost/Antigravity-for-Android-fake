package com.antigravity.remoteapp

/** Pixel-art sprite matrices for the interactive Pixel Robo-Cat, ported from design.md. */
object MeowCatSprites {
    const val TRANSPARENT = 0
    const val B: Int = 0xFF2F80FF.toInt()
    const val W: Int = 0xFFFFFFFF.toInt()
    const val K: Int = 0xFF18181B.toInt()
    const val Z: Int = 0xFF8CB8FF.toInt()
    const val H: Int = 0xFF5C9BFF.toInt()

    val body: Array<String> = arrayOf(
        ".....BBBBBBB.....",
        ".....BBBBBBB.....",
        ".....BBBBBBB....",
        "....BBBBBBBBB....",
        "....BBBBBBBBB...",
        "....BBKKBKKBB..."
    )

    val headOpen: Array<String> = arrayOf(
        "...B.........B...",
        "..BBB.......BBB..",
        "..BWB.......BWB..",
        ".BBBBBBBBBBBBBBB.",
        ".BBBBBBBBBBBBBBB.",
        ".BBBWBBBBBBBWBBB.",
        ".BBBWBBBBBBBWBBB.",
        ".BBBBBBBWBBBBBBB.",
        ".BBBBBBBBBBBBBBB."
    )

    val headBlink: Array<String> = arrayOf(
        "...B.........B...",
        "..BBB.......BBB..",
        "..BWB.......BWB..",
        ".BBBBBBBBBBBBBBB.",
        ".BBBBBBBBBBBBBBB.",
        ".BBBBBBBBBBBBBBB.",
        ".BBWWWBBBBBWWWBB.",
        ".BBBBBBBWBBBBBBB.",
        ".BBBBBBBBBBBBBBB."
    )

    val headPressed: Array<String> = arrayOf(
        ".................",
        "..BB.........BB..",
        ".BBWB.......BWBB.",
        ".BBBBBBBBBBBBBBB.",
        ".BBBBBBBBBBBBBBB.",
        ".BBBWBBBBBBBWBBB.",
        ".BBBWBBBBBBBWBBB.",
        ".BBBBBBBWBBBBBBB.",
        ".BBBBBBBBBBBBBBB."
    )

    val headEnjoy: Array<String> = arrayOf(
        ".................",
        "..BB.........BB..",
        ".BBWB.......BWBB.",
        ".BBBBBBBBBBBBBBB.",
        ".BBBBBBBBBBBBBBB.",
        ".BBWBWBBBBBWBWBB.",
        ".BBBWBBBBBBBWBBB.",
        ".BBBBBBBWBBBBBBB.",
        ".BBBBBBBBBBBBBBB."
    )

    val headBiteOpen: Array<String> = arrayOf(
        "..B...........B..",
        ".BBB.........BBB.",
        ".BWB.........BWB.",
        ".BBBBBBBBBBBBBBB.",
        ".BBWBBBBBBBBBWBB.",
        ".BBBWBBBBBBBWBBB.",
        ".BBBBBWKKKWBBBBB.",
        ".BBBBBKKKKKBBBBB.",
        ".BBBBBBBBBBBBBBB."
    )

    val headBiteChomp: Array<String> = arrayOf(
        "..B...........B..",
        ".BBB.........BBB.",
        ".BWB.........BWB.",
        ".BBBBBBBBBBBBBBB.",
        ".BBWBBBBBBBBBWBB.",
        ".BBBWBBBBBBBWBBB.",
        ".BBBBBWKWKWBBBBB.",
        ".BBBBBBBBBBBBBBB.",
        ".BBBBBBBBBBBBBBB."
    )

    val headSwat: Array<String> = arrayOf(
        "..B...........B..",
        ".BBB.........BBB.",
        ".BWB.........BWB.",
        ".BBBBBBBBBBBBBBB.",
        ".BBWBBBBBBBBBWBB.",
        ".BBBWBBBBBBBWBBB.",
        ".BBBBBBBBBBBBBBB.",
        ".BBBBBBWWWBBBBBB.",
        ".BBBBBBBBBBBBBBB."
    )

    val headFrames: Map<String, Array<String>> = mapOf(
        "open" to headOpen,
        "blink" to headBlink,
        "pressed" to headPressed,
        "enjoy" to headEnjoy,
        "bite_open" to headBiteOpen,
        "bite_chomp" to headBiteChomp,
        "swat" to headSwat
    )

    val heart: Array<String> = arrayOf(
        ".H.H.",
        "HHHHH",
        "HHHHH",
        ".HHH.",
        "..H.."
    )

    val zBig: Array<String> = arrayOf(
        "ZZZZZ",
        "...Z.",
        "..Z..",
        ".Z...",
        "ZZZZZ"
    )

    val zSmall: Array<String> = arrayOf(
        "ZZZZ",
        "..Z.",
        ".Z..",
        "ZZZZ"
    )

    val excl: Array<String> = arrayOf(
        "K",
        "K",
        "K",
        ".",
        "K"
    )

    val pawSwat: Array<String> = arrayOf(
        ".KKK.",
        "KKKKK",
        ".BBB.",
        ".BBB."
    )

    val swipe: Array<String> = arrayOf(
        "..K..K",
        ".K..K.",
        "K..K.."
    )

    fun colorFor(ch: Char): Int = when (ch) {
        'B' -> B
        'W' -> W
        'K' -> K
        'Z' -> Z
        'H' -> H
        else -> TRANSPARENT
    }
}
