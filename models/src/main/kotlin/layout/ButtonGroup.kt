package io.github.rakiir.universalremote.models.layout

/**
 * One button of a [ButtonGroup], or its caption if [commandIds] is empty.
 * [commandIds] are the catalog ids of the command, best first. [offset] is
 * from the middle of the group to the middle of this part.
 */
data class GroupPart(
    val name: String,
    val label: String,
    val commandIds: List<String>,
    val shape: ButtonShape,
    val offset: Point,
    val rotation: Int = 0,
)

/** Buttons that belong together and are added and moved as one. */
enum class ButtonGroup(val title: String, val parts: List<GroupPart>) {
    DIRECTIONS(
        "Direction pad",
        listOf(
            GroupPart("Up", "▲", listOf("up"), ButtonShape.ARC, ButtonGeometry.arcOffset),
            GroupPart("Left", "◀", listOf("left"), ButtonShape.ARC, ButtonGeometry.arcOffset.rotated(270), 270),
            GroupPart("Select", "OK", listOf("select", "ok"), ButtonShape.CIRCLE, Point(0f, 0f)),
            GroupPart("Right", "▶", listOf("right"), ButtonShape.ARC, ButtonGeometry.arcOffset.rotated(90), 90),
            GroupPart("Down", "▼", listOf("down"), ButtonShape.ARC, ButtonGeometry.arcOffset.rotated(180), 180),
        ),
    ),
    VOLUME("Volume", upAndDown("VOL", "Volume up", "vol-up", "Volume down", "vol-down")),
    CHANNEL("Channel", upAndDown("CH", "Channel up", "ch-up", "Channel down", "ch-down")),
    ;

    /** The parts at their normal size, around the middle of the group. */
    val bounds: Bounds = parts.map {
        val size = ButtonGeometry.fit(it.shape, it.rotation, 0f, 0f)
        Bounds.around(it.offset, size.width, size.height)
    }.reduce(Bounds::union)
}

private fun upAndDown(caption: String, up: String, upId: String, down: String, downId: String): List<GroupPart> {
    val distance = ButtonGeometry.fit(ButtonShape.TRIANGLE, 0, 0f, 0f).height / 2 + 14f
    return listOf(
        GroupPart(up, "+", listOf(upId), ButtonShape.TRIANGLE, Point(0f, -distance)),
        GroupPart(caption, caption, emptyList(), ButtonShape.TEXT, Point(0f, 0f)),
        GroupPart(down, "−", listOf(downId), ButtonShape.TRIANGLE, Point(0f, distance), 180),
    )
}
