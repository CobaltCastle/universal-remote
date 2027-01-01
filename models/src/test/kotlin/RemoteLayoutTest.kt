package io.github.rakiir.universalremote.models

import io.github.rakiir.universalremote.models.layout.Bounds
import io.github.rakiir.universalremote.models.layout.ButtonColor
import io.github.rakiir.universalremote.models.layout.ButtonGeometry
import io.github.rakiir.universalremote.models.layout.ButtonGroup
import io.github.rakiir.universalremote.models.layout.ButtonShape
import io.github.rakiir.universalremote.models.layout.Point
import io.github.rakiir.universalremote.models.layout.RemoteCanvas
import io.github.rakiir.universalremote.models.layout.Rotation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteLayoutTest {
    private val shapes = ButtonShape.entries - ButtonShape.TEXT
    private val turns = 0 until 360 step Rotation.STEP

    @Test fun rotationGoesAroundInStepsOf45Degrees() {
        assertEquals(45, Rotation.clockwise(0))
        assertEquals(0, Rotation.clockwise(315))
        assertEquals(315, Rotation.counterclockwise(0))
        assertEquals(90, Rotation.normalize(-270))
        assertEquals(45, Rotation.normalize(50))
    }

    @Test fun unknownStylesBecomeTheDefault() {
        assertEquals(ButtonShape.DEFAULT, ButtonShape.of("star"))
        assertEquals(ButtonColor.DEFAULT, ButtonColor.of(null))
        ButtonShape.entries.forEach { assertEquals(it, ButtonShape.of(it.id)) }
    }

    @Test fun textStaysInsideEveryShapeAtEveryRotation() {
        for (shape in shapes) for (turn in turns) for ((w, h) in listOf(10f to 20f, 90f to 20f, 60f to 40f)) {
            val fitted = ButtonGeometry.fit(shape, turn, w, h)
            for (x in listOf(-w / 2, 0f, w / 2)) for (y in listOf(-h / 2, h / 2)) {
                assertTrue("$shape at $turn° around $w x $h", ButtonGeometry.contains(fitted.outline, fitted.textCenter + Point(x, y)))
            }
        }
    }

    @Test fun shapesGrowWithTheTextAndKeepTheirProportions() {
        for (shape in shapes) for (turn in turns) {
            val small = ButtonGeometry.fit(shape, turn, 0f, 0f)
            val large = ButtonGeometry.fit(shape, turn, 110f, 20f)
            assertTrue("$shape at $turn°", large.width > small.width)
            assertEquals("$shape at $turn°", small.width / small.height, large.width / large.height, 0.001f)
        }
    }

    @Test fun nothingBecomesWiderThanTheCanvas() {
        for (shape in shapes) for (turn in turns) {
            assertTrue(ButtonGeometry.fit(shape, turn, 5_000f, 20f).width <= RemoteCanvas.WIDTH)
        }
    }

    @Test fun nearbyEdgesAndCentersLineUp() {
        val other = Bounds(100f, 100f, 200f, 140f)
        val snapped = RemoteCanvas.snap(Bounds(103f, 200f, 163f, 240f), listOf(other))
        assertEquals(-3f, snapped.move.x, 0.001f)
        assertEquals(100f, snapped.guideX!!, 0.001f)
    }

    @Test fun neighborsKeepAnEvenGap() {
        val other = Bounds(20f, 100f, 120f, 140f)
        val snapped = RemoteCanvas.snap(Bounds(125f, 101f, 185f, 141f), listOf(other))
        assertEquals(RemoteCanvas.GAP, 125f + snapped.move.x - other.right, 0.001f)
        assertEquals(-1f, snapped.move.y, 0.001f)
    }

    @Test fun withNothingNearCentersGoToTheGrid() {
        val box = Bounds.around(Point(100f, 100f), 50f, 40f)
        val snapped = RemoteCanvas.snap(box, emptyList())
        assertEquals(Point(96f, 96f), box.center + snapped.move)
        assertNull(snapped.guideX)
    }

    @Test fun buttonsCannotLeaveTheCanvas() {
        for (center in listOf(Point(-50f, -50f), Point(500f, 20f), Point(355f, 3f))) {
            val box = Bounds.around(center, 60f, 40f)
            val moved = box.moved(RemoteCanvas.snap(box, emptyList()).move)
            assertTrue("$moved", moved.left >= 0 && moved.right <= RemoteCanvas.WIDTH && moved.top >= 0)
        }
    }

    @Test fun droppedButtonsMoveOffOthersButCanStandClose() {
        fun outline(shape: ButtonShape, turn: Int, center: Point) = ButtonGeometry.fit(shape, turn, 0f, 0f).let { fitted ->
            fitted.outline.map { it + center - Point(fitted.width / 2, fitted.height / 2) }
        }
        val circle = outline(ButtonShape.CIRCLE, 0, Point(180f, 100f))
        val onTop = outline(ButtonShape.PILL, 0, Point(186f, 110f))
        val move = RemoteCanvas.moveOffOthers(listOf(onTop), listOf(circle))
        assertTrue("$move", move != Point(0f, 0f))
        assertTrue(onTop.none { ButtonGeometry.contains(circle, it + move) })
        // The boxes around these overlap, the triangles do not.
        val up = outline(ButtonShape.TRIANGLE, 0, Point(100f, 100f))
        val down = outline(ButtonShape.TRIANGLE, 180, Point(150f, 100f))
        assertTrue(Bounds.of(up).overlaps(Bounds.of(down)))
        assertEquals(Point(0f, 0f), RemoteCanvas.moveOffOthers(listOf(up), listOf(down)))
    }

    @Test fun aRowIsSpacedEvenlyAndKeepsItsOrder() {
        val boxes = listOf(Bounds(200f, 90f, 300f, 130f), Bounds(0f, 100f, 60f, 160f), Bounds(210f, 10f, 260f, 50f))
        val row = RemoteCanvas.spaceEvenly(boxes)!!.zip(boxes) { move, box -> box.moved(move) }
        assertEquals(1, row.map { Math.round(it.center.y * 100) }.toSet().size)
        val sorted = row.sortedBy { it.left }
        assertEquals(listOf(row[1], row[2], row[0]), sorted)
        val gaps = sorted.zipWithNext { a, b -> b.left - a.right } + sorted.first().left + (RemoteCanvas.WIDTH - sorted.last().right)
        gaps.forEach { assertEquals(gaps.first(), it, 0.01f) }
        assertNull(RemoteCanvas.spaceEvenly(List(4) { Bounds(0f, 0f, 100f, 40f) }))
    }

    @Test fun centeringOnlyMovesSideways() {
        val box = Bounds(10f, 50f, 70f, 90f)
        assertEquals(Point(180f, 70f), box.moved(RemoteCanvas.center(box)).center)
        val covering = listOf(Point(150f, 40f), Point(210f, 40f), Point(210f, 100f), Point(150f, 100f))
        val move = RemoteCanvas.moveOffOthers(listOf(covering), listOf(covering), onlyVertically = true)
        assertEquals(0f, move.x, 0f)
        assertTrue(move.y != 0f)
    }

    @Test fun newButtonsNeverCoverOthers() {
        val taken = mutableListOf<Bounds>()
        repeat(30) {
            val width = 60f + it % 4 * 40
            val height = 40f + it % 3 * 25
            val box = Bounds.around(RemoteCanvas.freeSpot(width, height, taken), width, height)
            assertTrue("$box", box.left >= 0 && box.right <= RemoteCanvas.WIDTH && box.top >= 0)
            assertFalse("$box", taken.any(box::overlaps))
            taken += box
        }
    }

    @Test fun oldRemotesKeepTheirRows() {
        val places = RemoteCanvas.arrange(List(5) { 96f to 40f }, perRow = 2)
        assertEquals(listOf(2, 2, 1), places.groupBy { it.y }.values.map { it.size })
        assertEquals(places[0].x, places[2].x, 0f)
        for (perRow in 1..6) {
            val sizes = List(13) { minOf(60f + it * 25, 340f) to 40f }
            val boxes = RemoteCanvas.arrange(sizes, perRow).zip(sizes) { at, (w, h) -> Bounds.around(at, w, h) }
            boxes.forEachIndexed { i, a -> assertFalse(boxes.drop(i + 1).any(a::overlaps)) }
            assertTrue(boxes.all { it.left >= 0 && it.right <= RemoteCanvas.WIDTH })
        }
    }

    @Test fun directionPadIsARing() {
        val parts = ButtonGroup.DIRECTIONS.parts.associateBy { it.name }
        val up = parts.getValue("Up").offset
        val right = parts.getValue("Right").offset
        assertTrue(up.y < 0 && right.x > 0)
        assertEquals(0f, up.x, 0.01f)
        assertEquals(-up.y, right.x, 0.01f)
        assertEquals(up.y, -parts.getValue("Down").offset.y, 0.01f)
        assertEquals(right.x, -parts.getValue("Left").offset.x, 0.01f)
    }

    @Test fun partsOfAGroupDoNotTouch() {
        for (group in ButtonGroup.entries) {
            val outlines = group.parts.map { part ->
                val fitted = ButtonGeometry.fit(part.shape, part.rotation, 0f, 0f)
                fitted.outline.map { it + part.offset - Point(fitted.width / 2, fitted.height / 2) }
            }
            outlines.forEachIndexed { i, a ->
                outlines.forEachIndexed { j, b -> if (i != j) assertFalse("$group", a.any { ButtonGeometry.contains(b, it) }) }
            }
        }
    }
}
