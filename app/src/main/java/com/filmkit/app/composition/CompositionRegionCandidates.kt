package com.filmkit.app.composition

import kotlin.math.max
import kotlin.math.min

/** Same-aspect framing search, covering all currently reachable zoom scales. */
internal object CompositionRegionCandidates {
    fun generate(
        minimumSide: Float,
        subjects: List<CompositionSubject>,
        pointedSubject: Pair<Float, Float>?,
    ): List<CompositionCrop> {
        require(minimumSide.isFinite() && minimumSide > 0f && minimumSide <= 1f)
        val full = CompositionCrop(0f, 0f, 1f, 1f, 0f)
        val result = linkedSetOf(full)
        // Score independently framed subjects, so a high-confidence bed or table
        // cannot eliminate the plant/person candidates elsewhere in the picture.
        val primaries = if (pointedSubject == null) subjects else
            listOfNotNull(primarySubject(subjects, pointedSubject))
        for (primary in primaries.ifEmpty { listOf(null) }) {
            val protected = if (primary == null) emptyList() else listOf(primary) + subjects.filter {
                it !== primary && related(primary.label, it.label) && overlapFraction(primary, it) >= .25f
            }
            val bounds = if (protected.isEmpty()) null else floatArrayOf(
                protected.minOf { it.left }, protected.minOf { it.top },
                protected.maxOf { it.right }, protected.maxOf { it.bottom },
            ).also {
                val padX = (it[2] - it[0]) * .06f
                val padY = (it[3] - it[1]) * .06f
                it[0] = max(0f, it[0] - padX)
                it[1] = max(0f, it[1] - padY)
                it[2] = min(1f, it[2] + padX)
                it[3] = min(1f, it[3] + padY)
            }
            val sides = mutableSetOf(.9f, .75f, .6f, .5f, .4f, 1f / 3f, .25f, minimumSide)
            if (bounds != null) sides.add(max(bounds[2] - bounds[0], bounds[3] - bounds[1]))
            for (side in sides.filter { it >= minimumSide && it < 1f }.sortedDescending()) {
                val xs = positions(side, bounds?.get(0), bounds?.get(2), pointedSubject?.first)
                val ys = positions(side, bounds?.get(1), bounds?.get(3), pointedSubject?.second)
                for (top in ys) for (left in xs) {
                    result.add(CompositionCrop(left, top, left + side, top + side, 0f))
                }
            }
        }
        return result.toList()
    }

    private val carriedObjects = setOf(
        "bicycle", "motorcycle", "horse", "skateboard", "surfboard", "snowboard", "skis",
        "tennis racket", "sports ball", "baseball bat", "baseball glove", "umbrella",
        "handbag", "backpack", "suitcase", "laptop", "book", "cell phone", "cup", "bottle",
    )

    private fun related(first: String, second: String): Boolean =
        (first == "person" && second in carriedObjects) ||
            (second == "person" && first in carriedObjects) ||
            setOf(first, second) == setOf("potted plant", "vase")

    private fun positions(side: Float, lower: Float?, upper: Float?, point: Float?): List<Float> {
        val end = 1f - side
        val start = max(0f, max(upper?.minus(side) ?: 0f, point?.minus(side * .96f) ?: 0f))
        val finish = min(end, min(lower ?: end, point?.minus(side * .04f) ?: end))
        if (finish < start - .00001f) return emptyList()
        return listOf(start, (start + max(start, finish)) / 2f, max(start, finish)).distinct()
    }

    private fun primarySubject(
        subjects: List<CompositionSubject>, point: Pair<Float, Float>,
    ): CompositionSubject? = subjects.filter {
        point.first in it.left..it.right && point.second in it.top..it.bottom
    }.minByOrNull { (it.right - it.left) * (it.bottom - it.top) }

    private fun overlapFraction(a: CompositionSubject, b: CompositionSubject): Float {
        val intersection = max(0f, min(a.right, b.right) - max(a.left, b.left)) *
            max(0f, min(a.bottom, b.bottom) - max(a.top, b.top))
        val area = min((a.right - a.left) * (a.bottom - a.top), (b.right - b.left) * (b.bottom - b.top))
        return if (area > 0f) intersection / area else 0f
    }
}
