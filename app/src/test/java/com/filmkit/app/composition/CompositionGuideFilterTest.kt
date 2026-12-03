package com.filmkit.app.composition

import org.junit.Assert.*
import org.junit.Test

class CompositionGuideFilterTest {
    private val crop = CompositionCrop(.125f, .125f, .875f, .875f, 3.5f)
    private val scores = CompositionScores(listOf(crop), 3f)

    private fun feed(filter: CompositionGuideFilter, value: CompositionScores = scores,
        age: Long = 20, change: Float = 0f, subject: Pair<Float, Float>? = null
    ) = filter.accept(value, 1000, 1000 + age, change, subject)

    @Test fun firstCompleteSearchImmediatelyProvidesAnActionableCrop() {
        val suggestion = feed(CompositionGuideFilter())!!
        assertEquals(crop, suggestion.crop)
        assertTrue(suggestion.canReframe)
    }

    @Test fun resetAndSceneChangesAllowTheNextFreshSearch() {
        val filter = CompositionGuideFilter()
        assertNotNull(feed(filter))
        assertNull(feed(filter, change = .2f))
        assertNotNull(feed(filter))
        filter.reset()
        assertNotNull(feed(filter))
    }

    @Test fun staleFutureAndNonfiniteResultsAreRejected() {
        for (age in listOf(-1L, CompositionGuideFilter.MAX_AGE_MS + 1)) {
            assertNull(feed(CompositionGuideFilter(), age = age))
        }
        assertNull(feed(CompositionGuideFilter(), change = Float.NaN))
        assertNull(feed(CompositionGuideFilter(), CompositionScores(listOf(crop), Float.NaN)))
    }

    @Test fun maximumAgeIsInclusiveAndPreservesPresentationTime() {
        val suggestion = feed(CompositionGuideFilter(), age = CompositionGuideFilter.MAX_AGE_MS)!!
        assertEquals(1000L, suggestion.sampledAtMs)
        assertEquals(crop, suggestion.crop)
    }

    @Test fun unchangedFullViewRetainsItsScoredGeometry() {
        for (values in listOf(CompositionScores(emptyList(), 3f),
            CompositionScores(listOf(crop), 3.4f),
            CompositionScores(listOf(CompositionCrop(0f, 0f, 1f, 1f, 5f)), 3f))) {
            assertFalse(feed(CompositionGuideFilter(), values)!!.canReframe)
        }
    }

    @Test fun nearFullWinnerRetainsItsScoredCoordinates() {
        val nearFull = GaicMath.candidates().first().copy(score = 5f)
        val suggestion = feed(CompositionGuideFilter(), CompositionScores(listOf(crop, nearFull), 3f))!!
        assertEquals(nearFull, suggestion.crop)
        assertTrue(suggestion.canReframe)
    }

    @Test fun gainThresholdRemainsInclusive() {
        for (gain in listOf(.34999f, .35f)) {
            val candidate = crop.copy(score = gain)
            val suggestion = feed(CompositionGuideFilter(), CompositionScores(listOf(candidate), 0f))!!
            assertEquals(gain >= .35f, suggestion.canReframe)
        }
    }

    @Test fun replacingACropWithFullViewRequiresIndependentConfirmation() {
        val filter = CompositionGuideFilter()
        assertTrue(feed(filter)!!.canReframe)
        val keep = CompositionScores(emptyList(), 3f)
        assertNull(feed(filter, keep))
        assertTrue(filter.awaitingConfirmation)
        assertFalse(feed(filter, keep)!!.canReframe)
        assertFalse(filter.awaitingConfirmation)
        assertNull(feed(filter))
        assertEquals(crop, feed(filter)!!.crop)
    }

    @Test fun pointedSubjectIsPreservedWithMargin() {
        assertFalse(feed(CompositionGuideFilter(), subject = .11f to .5f)!!.canReframe)
        assertTrue(feed(CompositionGuideFilter(), subject = .5f to .5f)!!.canReframe)
        val excludes = CompositionCrop(.3f, .3f, .9f, .9f, 5f)
        val selected = feed(CompositionGuideFilter(), CompositionScores(listOf(excludes, crop), 3f),
            subject = .2f to .5f)!!
        assertEquals(crop, selected.crop)
    }

    @Test fun invalidGeometryAndNonfiniteScoresCannotArmReframing() {
        for (bad in listOf(crop.copy(left = -.1f), crop.copy(right = .4f),
            crop.copy(score = Float.NaN), crop.copy(top = Float.NaN),
            CompositionCrop(.2f, .2f, .8f, .9f, 5f),
            crop.copy(left = .4f, top = .4f, right = .6f, bottom = .6f))) {
            assertFalse(feed(CompositionGuideFilter(), CompositionScores(listOf(bad), 3f))!!.canReframe)
        }
    }

    @Test fun jumpingCandidatesCannotContinuouslyReplaceDisplayedGuide() {
        val filter = CompositionGuideFilter()
        assertEquals(crop, feed(filter)!!.crop)
        val left = CompositionCrop(0f, .2f, .4f, .6f, 4f)
        val right = CompositionCrop(.6f, .2f, 1f, .6f, 4f)
        repeat(6) {
            val selected = if (it % 2 == 0) left else right
            assertNull(feed(filter, CompositionScores(listOf(selected), 3f)))
            assertTrue(filter.awaitingConfirmation)
        }
        assertNull(feed(filter, age = CompositionGuideFilter.MAX_AGE_MS + 1))
        assertFalse(filter.awaitingConfirmation)
    }

    @Test fun acceptsTwoThreeAndFourTimesSubregionsWithoutAdditionalFullSearches() {
        for (side in listOf(.5f, 1f / 3f, .25f)) {
            val selected = CompositionCrop(.1f, .2f, .1f + side, .2f + side, 3.5f)
            val suggestion = feed(CompositionGuideFilter(), CompositionScores(listOf(selected), 3f))!!
            assertEquals(selected, suggestion.crop)
            assertTrue(suggestion.canReframe)
        }
    }
}
