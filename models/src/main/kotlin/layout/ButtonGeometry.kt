package io.github.rakiir.universalremote.models.layout

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/** A position in canvas units. x grows to the right and y downwards. */
data class Point(val x: Float, val y: Float) {
    operator fun plus(o: Point) = Point(x + o.x, y + o.y)
    operator fun minus(o: Point) = Point(x - o.x, y - o.y)
    operator fun times(f: Float) = Point(x * f, y * f)

    fun rotated(degrees: Int): Point {
        val a = degrees * PI.toFloat() / 180f
        return Point(x * cos(a) - y * sin(a), x * sin(a) + y * cos(a))
    }
}

data class Bounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
    val center get() = Point((left + right) / 2, (top + bottom) / 2)

    fun moved(by: Point) = Bounds(left + by.x, top + by.y, right + by.x, bottom + by.y)
    fun grown(by: Float) = Bounds(left - by, top - by, right + by, bottom + by)
    fun overlaps(o: Bounds) = left < o.right && o.left < right && top < o.bottom && o.top < bottom
    fun union(o: Bounds) = Bounds(minOf(left, o.left), minOf(top, o.top), maxOf(right, o.right), maxOf(bottom, o.bottom))

    companion object {
        fun around(center: Point, width: Float, height: Float) =
            Bounds(center.x - width / 2, center.y - height / 2, center.x + width / 2, center.y + height / 2)

        fun of(points: List<Point>) =
            Bounds(points.minOf { it.x }, points.minOf { it.y }, points.maxOf { it.x }, points.maxOf { it.y })
    }
}

/**
 * A shape that was turned and sized for a text. [outline] is a closed polygon and
 * [textCenter] is where the middle of the upright text belongs, both measured from
 * the top left corner of the box of [width] by [height] around the visible shape.
 */
data class FittedShape(val outline: List<Point>, val width: Float, val height: Float, val textCenter: Point)

/**
 * Sizes and turns button shapes. Sizes are in canvas units, see [RemoteCanvas].
 * Every shape is a polygon, curves being many short lines, so drawing, touching
 * and fitting text all go by the same outline.
 */
object ButtonGeometry {
    const val RING_OUTER_RADIUS = 92f
    const val RING_INNER_RADIUS = 48f
    private const val ARC_HALF_ANGLE = 39f
    private const val TEXT_MARGIN_X = 6f
    private const val TEXT_MARGIN_Y = 3f

    /** A shape at its smallest size. [text] is where the text goes. */
    private class Base(val points: List<Point>, val text: Point = Point(0f, 0f))

    private val bases: Map<ButtonShape, Base> = ButtonShape.entries.associateWith { shape ->
        when (shape) {
            ButtonShape.PILL -> Base(rectangle(96f, 40f, 20f))
            ButtonShape.RECTANGLE -> Base(rectangle(84f, 48f, 8f))
            ButtonShape.SQUARE -> Base(rectangle(56f, 56f, 8f))
            ButtonShape.CIRCLE -> Base(ellipse(64f, 64f))
            ButtonShape.OVAL -> Base(ellipse(96f, 60f))
            ButtonShape.TRIANGLE -> {
                val side = 76f
                val height = side * sqrt(3f) / 2
                // Around the centroid, where there is the most room for text.
                Base(rounded(listOf(Point(0f, -height * 2 / 3), Point(side / 2, height / 3), Point(-side / 2, height / 3)), 7f))
            }
            ButtonShape.DIAMOND -> Base(rounded(listOf(Point(0f, -40f), Point(40f, 0f), Point(0f, 40f), Point(-40f, 0f)), 7f))
            ButtonShape.HEXAGON -> Base(rounded((0 until 6).map { Point(36f, 0f).rotated(it * 60) }, 5f))
            ButtonShape.ARC -> Base(arc(), Point(0f, -(RING_OUTER_RADIUS + RING_INNER_RADIUS) / 2))
            ButtonShape.TEXT -> Base(rectangle(24f, 20f, 0f))
        }
    }

    /** From the middle of the ring to the middle of the [ButtonShape.ARC] at its top. */
    val arcOffset: Point = Bounds.of(bases.getValue(ButtonShape.ARC).points).center

    /** The smallest shape of the same proportions, but never below its normal size, that the text fits into. */
    fun fit(shape: ButtonShape, rotation: Int, textWidth: Float, textHeight: Float): FittedShape {
        if (shape == ButtonShape.TEXT) {
            val width = maxOf(textWidth + 2 * TEXT_MARGIN_X, 24f)
            val height = maxOf(textHeight, 20f)
            return FittedShape(
                listOf(Point(0f, 0f), Point(width, 0f), Point(width, height), Point(0f, height)), width, height, Point(width / 2, height / 2),
            )
        }
        val base = bases.getValue(shape)
        val degrees = Rotation.normalize(rotation)
        val points = base.points.map { it.rotated(degrees) }
        val text = base.text.rotated(degrees)
        val edge = edgeOfText(textWidth / 2 + TEXT_MARGIN_X, textHeight / 2 + TEXT_MARGIN_Y)
        fun fits(scale: Float) = edge.all { contains(points, text + it * (1 / scale)) }

        val bounds = Bounds.of(points)
        val largest = maxOf(1f, (RemoteCanvas.WIDTH - 2 * RemoteCanvas.MARGIN) / bounds.width)
        var scale = 1f
        if (!fits(scale)) {
            var tooSmall = 1f
            scale = largest
            while (scale - tooSmall > 0.005f) {
                val middle = (scale + tooSmall) / 2
                if (fits(middle)) scale = middle else tooSmall = middle
            }
        }
        val corner = Point(bounds.left, bounds.top)
        return FittedShape(points.map { (it - corner) * scale }, bounds.width * scale, bounds.height * scale, (text - corner) * scale)
    }

    fun contains(polygon: List<Point>, p: Point): Boolean {
        var inside = false
        var previous = polygon.last()
        for (current in polygon) {
            if ((current.y > p.y) != (previous.y > p.y) &&
                p.x < (previous.x - current.x) * (p.y - current.y) / (previous.y - current.y) + current.x
            ) inside = !inside
            previous = current
        }
        return inside
    }

    /** Points all along the edge of the text, because the inside of an arc can cut into it between the corners. */
    private fun edgeOfText(x: Float, y: Float): List<Point> = (-4..4).flatMap {
        val f = it / 4f
        listOf(Point(x * f, -y), Point(x * f, y), Point(-x, y * f), Point(x, y * f))
    }

    private fun ellipse(width: Float, height: Float) = (0 until 96).map {
        val a = 2 * PI.toFloat() * it / 96
        Point(width / 2 * cos(a), height / 2 * sin(a))
    }

    private fun rectangle(width: Float, height: Float, radius: Float): List<Point> {
        val x = width / 2 - radius
        val y = height / 2 - radius
        if (radius == 0f) return listOf(Point(-x, -y), Point(x, -y), Point(x, y), Point(-x, y))
        return listOf(Point(x, -y) to -90, Point(x, y) to 0, Point(-x, y) to 90, Point(-x, -y) to 180).flatMap { (center, start) ->
            (0..16).map { center + polar(radius, start + it * 90f / 16) }
        }
    }

    /** Replaces the corners of a polygon by curves that start [cut] before the corner. */
    private fun rounded(corners: List<Point>, cut: Float): List<Point> = corners.flatMapIndexed { i, corner ->
        curve(
            towards(corner, corners[(i + corners.size - 1) % corners.size], cut), corner,
            towards(corner, corners[(i + 1) % corners.size], cut),
        )
    }

    private fun arc(): List<Point> {
        val cut = 7f
        fun degrees(length: Float, radius: Float) = length / radius * 180f / PI.toFloat()
        val outerEnd = ARC_HALF_ANGLE - degrees(cut, RING_OUTER_RADIUS)
        val innerEnd = ARC_HALF_ANGLE - degrees(cut, RING_INNER_RADIUS)
        fun at(radius: Float, angle: Float) = polar(radius, angle - 90)
        val a = ARC_HALF_ANGLE
        return (0..32).map { at(RING_OUTER_RADIUS, -outerEnd + 2 * outerEnd * it / 32) } +
            curve(at(RING_OUTER_RADIUS, outerEnd), at(RING_OUTER_RADIUS, a), at(RING_OUTER_RADIUS - cut, a)) +
            curve(at(RING_INNER_RADIUS + cut, a), at(RING_INNER_RADIUS, a), at(RING_INNER_RADIUS, innerEnd)) +
            (0..32).map { at(RING_INNER_RADIUS, innerEnd - 2 * innerEnd * it / 32) } +
            curve(at(RING_INNER_RADIUS, -innerEnd), at(RING_INNER_RADIUS, -a), at(RING_INNER_RADIUS + cut, -a)) +
            curve(at(RING_OUTER_RADIUS - cut, -a), at(RING_OUTER_RADIUS, -a), at(RING_OUTER_RADIUS, -outerEnd))
    }

    private fun polar(radius: Float, degrees: Float): Point {
        val a = degrees * PI.toFloat() / 180f
        return Point(radius * cos(a), radius * sin(a))
    }

    private fun towards(from: Point, to: Point, distance: Float): Point {
        val way = to - from
        return from + way * (distance / hypot(way.x, way.y))
    }

    private fun curve(from: Point, corner: Point, to: Point): List<Point> = (0..8).map {
        val t = it / 8f
        from * ((1 - t) * (1 - t)) + corner * (2 * t * (1 - t)) + to * (t * t)
    }
}
