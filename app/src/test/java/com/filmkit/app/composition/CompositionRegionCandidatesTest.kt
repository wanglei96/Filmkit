package com.filmkit.app.composition

import org.junit.Assert.*
import org.junit.Test

class CompositionRegionCandidatesTest {
    private fun subject(left: Float, top: Float, right: Float, bottom: Float, score: Float = .9f,
        label: String = "person") = CompositionSubject(left, top, right, bottom, score, 0, label)

    @Test fun unpointedSearchCoversTheWholeViewAtTwoThreeAndFourTimesZoom() {
        val regions = CompositionRegionCandidates.generate(.25f, emptyList(), null)
        assertEquals(CompositionCrop(0f, 0f, 1f, 1f, 0f), regions.first())
        for (side in listOf(.5f, 1f / 3f, .25f)) {
            val scale = regions.filter { kotlin.math.abs(it.right - it.left - side) < .00001f }
            assertEquals(9, scale.size)
            assertTrue(scale.any { it.left == 0f && it.top == 0f })
            assertTrue(scale.any { kotlin.math.abs(it.right - 1f) < .00001f && kotlin.math.abs(it.bottom - 1f) < .00001f })
        }
        for (region in regions) {
            assertEquals(region.right - region.left, region.bottom - region.top, .00001f)
            assertTrue(region.left >= 0f && region.top >= 0f && region.right <= 1f && region.bottom <= 1f)
        }
    }

    @Test fun reachableZoomLimitConstrainsEveryCandidate() {
        val regions = CompositionRegionCandidates.generate(.57f, emptyList(), null)
        assertTrue(regions.all { it.right - it.left >= .56999f })
        assertTrue(regions.any { kotlin.math.abs(it.right - it.left - .57f) < .00001f })
        assertEquals(1, CompositionRegionCandidates.generate(1f, emptyList(), null).size)
    }

    @Test fun overlappingRiderAndMotorcycleRemainInsideEveryProposedCrop() {
        val rider = subject(.15f, .45f, .28f, .68f)
        val motorcycle = subject(.12f, .6f, .38f, .75f, .85f, "motorcycle")
        val regions = CompositionRegionCandidates.generate(.25f, listOf(rider, motorcycle), null)
        assertTrue(regions.size > 1)
        assertTrue(regions.any { it.right - it.left < .51f })
        for (region in regions) {
            assertTrue(region.left <= .12f && region.top <= .45f && region.right >= .38f && region.bottom >= .75f)
        }
    }

    @Test fun focusTapChoosesItsObjectBeforeAutomaticConfidence() {
        val left = subject(.1f, .1f, .25f, .3f, .95f)
        val right = subject(.75f, .6f, .9f, .8f, .8f)
        val regions = CompositionRegionCandidates.generate(.25f, listOf(left, right), .8f to .7f)
        assertTrue(regions.any { it.right - it.left < .34f })
        assertTrue(regions.all { it.left <= right.left && it.top <= right.top && it.right >= right.right && it.bottom >= right.bottom })
    }

    @Test fun largeBedCannotRemoveIndependentPlantCandidates() {
        val bed = subject(0f, .465f, .951f, 1f, .715f, "bed")
        val plant = subject(.021f, .312f, .453f, .559f, .662f, "potted plant")
        val regions = CompositionRegionCandidates.generate(.25f, listOf(bed, plant), null)
        assertTrue(regions.any { it.right - it.left <= .5f && it.left <= plant.left &&
            it.top <= plant.top && it.right >= plant.right && it.bottom >= plant.bottom })
    }

    @Test fun unrelatedVaseAndPlantsDoNotGrowOneTransitiveWholeViewConstraint() {
        val vase = subject(.151f, .485f, .467f, .858f, .714f, "vase")
        val distantPlant = subject(.779f, 0f, .995f, .240f, .545f, "potted plant")
        val largePlant = subject(0f, .025f, .555f, .646f, .533f, "potted plant")
        val regions = CompositionRegionCandidates.generate(.25f, listOf(vase, distantPlant, largePlant), null)
        assertTrue(regions.any { it.right - it.left < .4f && it.left <= distantPlant.left &&
            it.right >= distantPlant.right && it.top <= distantPlant.top && it.bottom >= distantPlant.bottom })
    }
}
