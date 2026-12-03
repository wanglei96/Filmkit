package com.filmkit.app.composition

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class GaicCompositionModelTest {
    @Test fun candidatesKeepVisibleAspectAndScale() {
        val boxes = GaicMath.candidates()
        assertEquals(14, boxes.size)
        assertEquals(CompositionCrop(0.5f / 12, 0.5f / 12, 11.5f / 12, 11.5f / 12, 0f), boxes.first())
        assertEquals(14, boxes.distinct().size)
        assertEquals(listOf(1, 4, 9), listOf(11, 10, 9).map { side ->
            boxes.count { kotlin.math.abs((it.right - it.left) - side / 12f) < 0.000001f }
        })
        for (box in boxes) {
            assertTrue(box.left > 0 && box.top > 0)
            assertTrue(box.right < 1 && box.bottom < 1)
            assertEquals(box.right - box.left, box.bottom - box.top, 0.000001f)
            assertTrue(box.right - box.left >= 0.749999f)
        }
    }

    @Test fun candidatesMatchAuthorGenericAnchorSameAspectSubset() {
        val expected = mutableSetOf<CompositionCrop>()
        // Independent transcription of croppingDataset.generate_bboxes' loops,
        // restricted to equal normalized width/height and its >.4999 area test.
        for (top in 0..3) for (left in 0..3) {
            for (bottom in 8..11) for (right in 8..11) {
                if (right - left == bottom - top &&
                    (right - left) * (bottom - top) > 0.4999 * 12 * 12
                ) {
                    expected.add(CompositionCrop(
                        (left + 0.5f) / 12, (top + 0.5f) / 12,
                        (right + 0.5f) / 12, (bottom + 0.5f) / 12, 0f,
                    ))
                }
            }
        }
        assertEquals(expected, GaicMath.candidates().toSet())
    }

    @Test fun nearFullReferenceRetainsDiscardedContext() {
        val output = ByteBuffer.allocate(9 * 9 * 16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        GaicMath.align(FloatArray(6 * 7 * 8) { 1f }, 7, 6, 112, 96,
            listOf(GaicMath.candidates().first()), output)
        assertTrue((0 until 81).any { pixel -> output[pixel * 16 + 8] > 0f })
    }

    @Test fun dynamicInputSupportsPortraitAndXpan() {
        assertEquals(256 to 448, GaicMath.inputSize(288, 512))
        assertEquals(672 to 256, GaicMath.inputSize(512, 192))
        assertEquals(1376 to 256, GaicMath.inputSize(512, 96))
        assertEquals(256 to 256, GaicMath.inputSize(100, 100))
    }

    @Test fun rgbUsesAuthorDivisorAndChannelOrder() {
        val result = ByteBuffer.allocate(3 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        GaicMath.prepareRgb(intArrayOf(0xffff8000.toInt()), 1, 1, 1, 1, result)
        assertEquals((255f / 256 - 0.485f) / 0.229f, result[0], 0.000001f)
        assertEquals((128f / 256 - 0.456f) / 0.224f, result[1], 0.000001f)
        assertEquals(-0.406f / 0.225f, result[2], 0.000001f)
    }

    @Test fun resizeMatchesOpenCvFixedPointRounding() {
        val pixels = IntArray(11 * 17) { index ->
            val r = (index * 3 * 37) % 256
            val g = ((index * 3 + 1) * 37) % 256
            val b = ((index * 3 + 2) * 37) % 256
            (255 shl 24) or (r shl 16) or (g shl 8) or b
        }
        val output = ByteBuffer.allocate(64 * 32 * 3 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        GaicMath.prepareRgb(pixels, 17, 11, 64, 32, output)
        val fixture = listOf(File("../tools/ai-composition/fixtures/resize-rgb.u8"),
            File("tools/ai-composition/fixtures/resize-rgb.u8")).first { it.isFile }.readBytes()
        val mean = floatArrayOf(0.485f, 0.456f, 0.406f)
        val std = floatArrayOf(0.229f, 0.224f, 0.225f)
        for (index in fixture.indices) {
            val expected = ((fixture[index].toInt() and 255) / 256f - mean[index % 3]) / std[index % 3]
            assertEquals("pixel $index", expected, output[index], 0.000001f)
        }
    }

    @Test fun alignMatchesOriginalCIncludingBordersAndDiscardMask() {
        val features = FloatArray(6 * 7 * 8) { (it % 97 - 48) / 32f }
        val pixelBoxes = listOf(
            floatArrayOf(0f, 0f, 112f, 96f),
            floatArrayOf(7.5f, 3.25f, 96.5f, 82.75f),
            floatArrayOf(0f, 0f, 16f, 16f),
            floatArrayOf(96f, 80f, 112f, 96f),
        )
        val boxes = pixelBoxes.map { CompositionCrop(it[0] / 112, it[1] / 96, it[2] / 112, it[3] / 96, 0f) }
        val output = ByteBuffer.allocate(4 * 9 * 9 * 16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        GaicMath.align(features, 7, 6, 112, 96, boxes, output)
        val fixture = listOf(File("../tools/ai-composition/fixtures/alignment.f32"),
            File("tools/ai-composition/fixtures/alignment.f32")).first { it.isFile }
        val expected = ByteBuffer.wrap(fixture.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        assertEquals(expected.capacity(), output.capacity())
        for (index in 0 until expected.capacity()) {
            assertEquals("sample $index", expected[index], output[index], 0.000003f)
        }
        // Discarded-region features of the full frame must be zero.
        for (pixel in 0 until 81) for (channel in 8..15) {
            assertEquals(0f, output[pixel * 16 + channel], 0f)
        }
    }
}
