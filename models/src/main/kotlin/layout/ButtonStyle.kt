package io.github.rakiir.universalremote.models.layout

/**
 * The shapes a button can have. The [id] is what is stored in the database and in
 * backups, so it must not change.
 */
enum class ButtonShape(val id: String, val title: String, /** False if a rotated shape looks the same. */ val rotates: Boolean = true) {
    PILL("pill", "Pill"),
    RECTANGLE("rectangle", "Rectangle"),
    SQUARE("square", "Square"),
    CIRCLE("circle", "Circle", rotates = false),
    OVAL("oval", "Oval"),
    TRIANGLE("triangle", "Triangle"),
    DIAMOND("diamond", "Diamond"),
    HEXAGON("hexagon", "Hexagon"),
    /** A quarter of a ring; four of them make a direction pad. */
    ARC("arc", "Arc"),
    /** Only the text, without anything around it. */
    TEXT("text", "Text only", rotates = false),
    ;

    companion object {
        val DEFAULT = PILL

        /** Unknown ids, for example from a newer version's backup, become the default shape. */
        fun of(id: String?): ButtonShape = entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

/** Button colors by name. What they look like is up to the screens. */
enum class ButtonColor(val id: String, val title: String) {
    DEFAULT("default", "Default"),
    RED("red", "Red"),
    ORANGE("orange", "Orange"),
    YELLOW("yellow", "Yellow"),
    GREEN("green", "Green"),
    BLUE("blue", "Blue"),
    CYAN("cyan", "Cyan"),
    PURPLE("purple", "Purple"),
    LIGHT_GREY("light-grey", "Light grey"),
    ;

    companion object {
        fun of(id: String?): ButtonColor = entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

/** Clockwise rotation in steps of 45°, always from 0 to 315. */
object Rotation {
    const val STEP = 45

    fun normalize(degrees: Int): Int = Math.floorMod(Math.round(degrees / STEP.toFloat()) * STEP, 360)
    fun clockwise(degrees: Int): Int = normalize(degrees + STEP)
    fun counterclockwise(degrees: Int): Int = normalize(degrees - STEP)
}
