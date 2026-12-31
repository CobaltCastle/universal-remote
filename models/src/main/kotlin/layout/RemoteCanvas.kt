package io.github.rakiir.universalremote.models.layout

import kotlin.math.abs

/** Where something being dragged goes, and the lines it lined up with, if any. */
data class Snapped(val move: Point, val guideX: Float? = null, val guideY: Float? = null)

/**
 * The surface buttons are placed on. It is always [WIDTH] units wide and as high as
 * its buttons need; the screen scales it, so a layout looks the same on every phone.
 */
object RemoteCanvas {
    const val WIDTH = 360f
    const val MARGIN = 8f
    /** The distance kept between buttons that are placed next to each other. */
    const val GAP = 8f
    const val GRID = 12f
    /** How close something has to be to line up with something else. */
    const val REACH = 6f
    /** Keeps a damaged backup from making a remote that never ends. */
    const val MAX_HEIGHT = 10_000f

    /**
     * Moves [box] a little so that it lines up with the middle of the canvas or with
     * the edges and centers of [others], or sits one [GAP] beside them. If nothing is near, its
     * center goes to the grid. The result always lies on the canvas.
     */
    fun snap(box: Bounds, others: List<Bounds>): Snapped {
        val inside = keepOnCanvas(box)
        val b = box.moved(inside)
        val besides = others.filter { b.top < it.bottom && it.top < b.bottom }
        val stacked = others.filter { b.left < it.right && it.left < b.right }
        val (x, guideX) = snapAxis(
            b.left, b.right,
            lines = others.map { it.left to it.right },
            neighbors = besides.map { it.left to it.right },
            middle = WIDTH / 2,
        )
        val (y, guideY) = snapAxis(
            b.top, b.bottom,
            lines = others.map { it.top to it.bottom },
            neighbors = stacked.map { it.top to it.bottom },
            middle = null,
        )
        val snapped = b.moved(Point(x, y))
        val back = keepOnCanvas(snapped)
        return Snapped(
            inside + Point(x, y) + back,
            guideX.takeIf { back.x == 0f },
            guideY.takeIf { back.y == 0f },
        )
    }

    private fun snapAxis(
        start: Float, end: Float, lines: List<Pair<Float, Float>>, neighbors: List<Pair<Float, Float>>, middle: Float?,
    ): Pair<Float, Float?> {
        val center = (start + end) / 2
        // Pairs of how far to move and the line to show for it.
        val options = buildList<Pair<Float, Float?>> {
            middle?.let { add(it - center to it) }
            lines.forEach { (from, to) ->
                add((from + to) / 2 - center to (from + to) / 2)
                add(from - start to from)
                add(to - end to to)
            }
            neighbors.forEach { (from, to) ->
                add(to + GAP - start to null)
                add(from - GAP - end to null)
            }
        }
        return options.filter { abs(it.first) <= REACH }.minByOrNull { abs(it.first) }
            ?: (Math.round(center / GRID) * GRID - center to null)
    }

    /** How far [box] has to move to lie on the canvas. */
    fun keepOnCanvas(box: Bounds): Point = Point(
        when {
            box.width > WIDTH -> WIDTH / 2 - box.center.x
            box.left < 0 -> -box.left
            box.right > WIDTH -> WIDTH - box.right
            else -> 0f
        },
        when {
            box.top < 0 -> -box.top
            box.bottom > MAX_HEIGHT -> MAX_HEIGHT - box.bottom
            else -> 0f
        },
    )

    /**
     * How far shapes that were dropped on others have to move to the nearest place where they cover nothing.
     * It goes by the [outlines] and not by the boxes around them, so triangles can stand point to side.
     * With [onlyVertically], what was just lined up sideways stays so.
     */
    fun moveOffOthers(outlines: List<List<Point>>, others: List<List<Point>>, onlyVertically: Boolean = false): Point {
        val nowhere = Point(0f, 0f)
        val step = GRID / 2
        val box = outlines.map(Bounds::of).reduce(Bounds::union)
        val obstacles = others.map { it to Bounds.of(it) }
        fun free(move: Point) = keepOnCanvas(box.moved(move)) == nowhere && outlines.none { outline ->
            val moved = outline.map { it + move }
            val bounds = Bounds.of(moved)
            obstacles.any { (other, area) -> bounds.overlaps(area) && cover(moved, other) }
        }
        if (free(nowhere)) return nowhere
        val steps = (WIDTH / step).toInt()
        val columns = if (onlyVertically) 0..0 else -steps..steps
        val rows = if (onlyVertically) -5 * steps..5 * steps else -steps..steps
        return columns.flatMap { x -> rows.map { y -> Point(x * step, y * step) } }
            .sortedBy { it.x * it.x + it.y * it.y }
            .firstOrNull(::free) ?: nowhere
    }

    /** How far a box has to move sideways to be in the middle. */
    fun center(box: Bounds): Point = Point(WIDTH / 2 - box.center.x, 0f)

    /**
     * How far each box has to move so that they stand in one row, in the order they have from
     * left to right, with the same space between them and at both ends. Null if they are too wide for that.
     */
    fun spaceEvenly(boxes: List<Bounds>): List<Point>? {
        val gap = (WIDTH - boxes.sumOf { it.width.toDouble() }.toFloat()) / (boxes.size + 1)
        if (boxes.isEmpty() || gap < 0) return null
        val middle = maxOf(boxes.map { it.center.y }.average().toFloat(), boxes.maxOf { it.height } / 2)
        val moves = arrayOfNulls<Point>(boxes.size)
        var left = gap
        boxes.withIndex().sortedWith(compareBy({ it.value.center.x }, { it.value.center.y })).forEach { (i, box) ->
            moves[i] = Point(left - box.left, middle - box.center.y)
            left += box.width + gap
        }
        return moves.map { it!! }
    }

    private fun cover(a: List<Point>, b: List<Point>) =
        ButtonGeometry.contains(a, Bounds.of(b).center) || ButtonGeometry.contains(b, Bounds.of(a).center) ||
            a.any { ButtonGeometry.contains(b, it) } || b.any { ButtonGeometry.contains(a, it) }

    /** The center of the first free place for a box of this size, from the top left. */
    fun freeSpot(width: Float, height: Float, taken: List<Bounds>): Point {
        val lastLeft = maxOf(MARGIN, WIDTH - MARGIN - width)
        // Next to something is as good a place as on the grid, and leaves fewer holes.
        val lefts = (listOf(MARGIN) + taken.map { it.right + GAP }).filter { it in MARGIN..lastLeft }.distinct().sorted()
        val tops = (listOf(MARGIN) + taken.map { it.bottom + GAP }).filter { it >= MARGIN }.distinct().sorted()
        for (top in tops) for (left in lefts) {
            val box = Bounds(left, top, left + width, top + height)
            if (taken.none { it.grown(GAP - 0.5f).overlaps(box) }) return box.center
        }
        return Point(MARGIN + width / 2, tops.last() + height / 2)
    }

    /**
     * Places buttons of remotes made before buttons could be moved freely: in order, [perRow] in
     * each row as they were, or fewer where they are too wide. They start below [top].
     */
    fun arrange(sizes: List<Pair<Float, Float>>, perRow: Int, top: Float = 0f): List<Point> {
        val columns = perRow.coerceIn(1, 6)
        val cell = (WIDTH - 2 * MARGIN) / columns
        val places = mutableListOf<Point>()
        var y = top + MARGIN
        sizes.chunked(columns).forEach { row ->
            if (row.all { it.first <= cell - GAP }) {
                val height = row.maxOf { it.second }
                row.indices.forEach { places += Point(MARGIN + cell * (it + 0.5f), y + height / 2) }
                y += height + GAP
                return@forEach
            }
            var rest = row
            while (rest.isNotEmpty()) {
                var used = 0f
                val line = rest.takeWhile { size -> (used + size.first <= WIDTH - 2 * MARGIN).also { used += size.first + GAP } }
                    .ifEmpty { rest.take(1) }
                val height = line.maxOf { it.second }
                var x = MARGIN
                line.forEach { places += Point(x + it.first / 2, y + height / 2); x += it.first + GAP }
                y += height + GAP
                rest = rest.drop(line.size)
            }
        }
        return places
    }
}
