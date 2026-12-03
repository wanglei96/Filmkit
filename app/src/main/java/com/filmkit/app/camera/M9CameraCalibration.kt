package com.filmkit.app.camera

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.params.ColorSpaceTransform

/** Read the selected physical sensor's calibration, never the adapted output CCM. */
internal object M9CameraCalibration {
    fun sceneWhite(ch: CameraCharacteristics?, neutral: FloatArray): DoubleArray? = runCatching {
        requireNotNull(ch)
        fun matrix(value: ColorSpaceTransform?) = value?.let {
            DoubleArray(9) { i -> it.getElement(i % 3, i / 3).toDouble() }
        }
        val first = matrix(ch.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1))
        val second = matrix(ch.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM2))
        val calibration1 = matrix(ch.get(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM1))
        val calibration2 = matrix(ch.get(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM2))
        val illuminant1 = ch.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1) ?: 0
        val illuminant2 = ch.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT2)?.toInt() ?: 0
        val identity = doubleArrayOf(1.0,0.0,0.0, 0.0,1.0,0.0, 0.0,0.0,1.0)
        val c = if (first != null) {
            M9ColorTransform.Calibration(first, second, illuminant1, illuminant2,
                calibration1 ?: identity, calibration2 ?: identity)
        } else {
            M9ColorTransform.Calibration(requireNotNull(second), null, illuminant2, 0,
                calibration2 ?: identity)
        }
        M9ColorTransform.sceneWhite(c, neutral.map { it.toDouble() }.toDoubleArray())
    }.getOrNull()
}
