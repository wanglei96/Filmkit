package com.filmkit.app.camera

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.round
import kotlin.math.sqrt

/** DNG CM/neutral white recovery and M9 CM-only colour bridge.
 * Follows PhotonCamera 721d6c7c DngSdkColorSpec / DirectCameraColorTransform,
 * derived from dng_color_spec (Robertson dual-illuminant interpolation, Bradford).
 * All matrices are row-major doubles; source ForwardMatrix is deliberately absent:
 * it describes adapted D50 output and cannot identify the scene illuminant.
 */
internal object M9ColorTransform {
    private val identity = doubleArrayOf(1.0,0.0,0.0, 0.0,1.0,0.0, 0.0,0.0,1.0)
    private val pcs = doubleArrayOf(.9642957,1.0,.8251046)
    private val d50 = doubleArrayOf(.3457,.3585)
    private val bradford = doubleArrayOf(.8951,.2664,-.1614, -.7502,1.7135,.0367, .0389,-.0685,1.0296)
    private val d65ToD50 = doubleArrayOf(1.0478112,.0228866,-.0501270, .0295424,.9904844,-.0170491, -.0092345,.0150436,.7521316)
    // Constructed from BT.2020 primaries and D65, tools/rec2020-domain-matrices.py.
    private val recToXyz = doubleArrayOf(.6369580483012914,.1446169035862083,.1688809751641721,
        .2627002120112671,.6779980715188708,.0593017164698620, 0.0,.0280726930490874,1.060985057710791)

    internal data class Calibration(
        val first: DoubleArray, val second: DoubleArray?, val illuminant1: Int, val illuminant2: Int,
        val calibration1: DoubleArray = identity.copyOf(), val calibration2: DoubleArray = identity.copyOf(),
    )
    private data class Prepared(val first: DoubleArray, val second: DoubleArray, val t1: Double, val t2: Double) {
        fun at(xy: DoubleArray): DoubleArray {
            val t = temperature(xy)
            val weight = when {
                t <= t1 || abs(t1-t2) < 1e-6 -> 1.0
                t >= t2 -> 0.0
                else -> ((1/t-1/t2)/(1/t1-1/t2)).coerceIn(0.0,1.0)
            }
            return DoubleArray(9) { first[it]*weight + second[it]*(1-weight) }
        }
    }
    private fun prepare(c: Calibration): Prepared {
        fun normalize(m: DoubleArray): DoubleArray {
            require(m.size == 9 && m.all { it.isFinite() })
            val maximum = vector(m, pcs).maxOrNull()!!
            require(maximum > 0)
            val scale = if (maximum < .99 || maximum > 1.01) maximum else 1.0
            return DoubleArray(9) { round(m[it]/scale*10000)/10000 }
        }
        var a = multiply(c.calibration1, normalize(c.first))
        var b = c.second?.let { multiply(c.calibration2, normalize(it)) }
        var ta = illuminantTemperature(c.illuminant1)
        var tb = illuminantTemperature(c.illuminant2)
        if (b == null || ta <= 0 || tb <= 0 || abs(ta-tb)<1e-6) {
            b = a; ta=5000.0; tb=5000.0
        } else if (ta > tb) {
            val m=a; a=b; b=m
            val t=ta; ta=tb; tb=t
        }
        return Prepared(a,b,ta,tb)
    }
    internal fun sceneWhite(c: Calibration, neutral: DoubleArray): DoubleArray {
        require(neutral.size == 3 && neutral.all { it.isFinite() && it > 0 })
        val p = prepare(c)
        var last = d50.copyOf()
        repeat(30) { pass ->
            val xyz = vector(inverse(p.at(last)), neutral)
            val sum = xyz.sum()
            require(sum.isFinite() && sum > 1e-6)
            val next = doubleArrayOf(xyz[0]/sum,xyz[1]/sum)
            require(validWhite(next))
            if (abs(next[0]-last[0])+abs(next[1]-last[1]) < 1e-7) return next
            if (pass == 29) return DoubleArray(2) { (last[it]+next[it])*.5 }
            last=next
        }
        return last
    }
    internal fun isFirmware(bytes: ByteArray): Boolean = bytes.size >= 4 &&
        bytes[0] == 70.toByte() && bytes[1] == 75.toByte() && bytes[2] == 77.toByte() && bytes[3] == 49.toByte()

    internal fun workingToCamera(bytes: ByteArray, white: DoubleArray): DoubleArray {
        require(isFirmware(bytes) && bytes.size == 2148 && validWhite(white))
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(buffer.getInt(4)==1 && buffer.getInt(8)==2 && buffer.getInt(12)==0)
        require(buffer.getShort(60).toInt()==17 && buffer.getShort(80).toInt()==21)
        fun cm(offset: Int)=DoubleArray(9) { buffer.getShort(offset+2+2*it).toDouble()/10000 }
        val matrix = prepare(Calibration(cm(60),cm(80),17,21)).at(white)
        val cameraWhite = vector(matrix, xyz(white))
        val maximum = cameraWhite.maxOrNull()!!
        require(maximum.isFinite() && maximum > 0)
        for(i in 0..2) cameraWhite[i]=(cameraWhite[i]/maximum).coerceIn(.001,1.0)
        val sourceCone = vector(bradford,xyz(d50))
        val destinationCone = vector(bradford,xyz(white))
        val ratio=DoubleArray(3) {
            (if(sourceCone[it]>0) destinationCone[it].coerceAtLeast(0.0)/sourceCone[it] else 10.0).coerceIn(.1,10.0)
        }
        val adaptation=multiply(multiply(inverse(bradford),diagonal(ratio)),bradford)
        val pcsToCamera=multiply(matrix,adaptation)
        val scale=vector(pcsToCamera,pcs).maxOrNull()!!
        require(scale.isFinite() && scale>0)
        for(i in pcsToCamera.indices) pcsToCamera[i]/=scale
        val cameraToRec=multiply(multiply(inverse(multiply(d65ToD50,recToXyz)),inverse(pcsToCamera)),diagonal(cameraWhite))
        return inverse(cameraToRec)
    }
    private fun validWhite(xy: DoubleArray)=xy.size==2 && xy.all { it.isFinite() && it>0 } && xy.sum()<1
    private fun xyz(xy: DoubleArray)=doubleArrayOf(xy[0]/xy[1],1.0,(1-xy[0]-xy[1])/xy[1])
    private fun diagonal(v: DoubleArray)=DoubleArray(9) { if(it/3==it%3) v[it/3] else 0.0 }
    private fun vector(m: DoubleArray,v: DoubleArray)=DoubleArray(3) { r -> (0..2).sumOf { m[3*r+it]*v[it] } }
    private fun multiply(a: DoubleArray,b: DoubleArray): DoubleArray {
        require(a.size==9 && b.size==9 && a.all { it.isFinite() } && b.all { it.isFinite() })
        return DoubleArray(9) { i -> (0..2).sumOf { a[i/3*3+it]*b[it*3+i%3] } }
    }
    private fun inverse(m: DoubleArray): DoubleArray {
        val det=m[0]*(m[4]*m[8]-m[5]*m[7])-m[1]*(m[3]*m[8]-m[5]*m[6])+m[2]*(m[3]*m[7]-m[4]*m[6])
        require(det.isFinite() && abs(det)>1e-12)
        return doubleArrayOf(m[4]*m[8]-m[5]*m[7], m[2]*m[7]-m[1]*m[8], m[1]*m[5]-m[2]*m[4],
            m[5]*m[6]-m[3]*m[8],m[0]*m[8]-m[2]*m[6],m[2]*m[3]-m[0]*m[5],
            m[3]*m[7]-m[4]*m[6],m[1]*m[6]-m[0]*m[7],m[0]*m[4]-m[1]*m[3]).map { it/det }.toDoubleArray()
    }
    internal fun temperature(xy: DoubleArray): Double {
        require(validWhite(xy))
        val den=1.5-xy[0]+6*xy[1]
        val u=2*xy[0]/den; val v=3*xy[1]/den
        var previous=0.0
        for(i in 1 until table.size) {
            val row=table[i];val du=1/sqrt(1+row[3]*row[3]);val dv=row[3]*du
            val distance=-(u-row[1])*dv+(v-row[2])*du
            if(distance<=0 || i==table.lastIndex) {
                val dt=-distance.coerceAtMost(0.0)
                val fraction=if(i==1) 0.0 else dt/(previous+dt)
                return (1e6/(table[i-1][0]*fraction+row[0]*(1-fraction))).coerceIn(1000.0,100000.0)
            }
            previous=distance
        }
        error("Robertson white recovery failed")
    }
    private fun illuminantTemperature(code: Int): Double=when(code) {
        3,17 -> 2850.0;24 -> 3200.0;23 -> 5000.0;1,4,9,18,20 -> 5500.0
        10,19,21 -> 6500.0;11,22 -> 7500.0;12 -> 6400.0;2,14 -> 4150.0
        13 -> 5050.0;15 -> 3525.0;16 -> 2925.0;else -> 0.0
    }
    private val table=arrayOf(
        doubleArrayOf(0.0, 0.18006, 0.26352, -0.24341),
        doubleArrayOf(10.0, 0.18066, 0.26589, -0.25479),
        doubleArrayOf(20.0, 0.18133, 0.26846, -0.26876),
        doubleArrayOf(30.0, 0.18208, 0.27119, -0.28539),
        doubleArrayOf(40.0, 0.18293, 0.27407, -0.30470),
        doubleArrayOf(50.0, 0.18388, 0.27709, -0.32675),
        doubleArrayOf(60.0, 0.18494, 0.28021, -0.35156),
        doubleArrayOf(70.0, 0.18611, 0.28342, -0.37915),
        doubleArrayOf(80.0, 0.18740, 0.28668, -0.40955),
        doubleArrayOf(90.0, 0.18880, 0.28997, -0.44278),
        doubleArrayOf(100.0, 0.19032, 0.29326, -0.47888),
        doubleArrayOf(125.0, 0.19462, 0.30141, -0.58204),
        doubleArrayOf(150.0, 0.19962, 0.30921, -0.70471),
        doubleArrayOf(175.0, 0.20525, 0.31647, -0.84901),
        doubleArrayOf(200.0, 0.21142, 0.32312, -1.0182),
        doubleArrayOf(225.0, 0.21807, 0.32909, -1.2168),
        doubleArrayOf(250.0, 0.22511, 0.33439, -1.4512),
        doubleArrayOf(275.0, 0.23247, 0.33904, -1.7298),
        doubleArrayOf(300.0, 0.24010, 0.34308, -2.0637),
        doubleArrayOf(325.0, 0.24702, 0.34655, -2.4681),
        doubleArrayOf(350.0, 0.25591, 0.34951, -2.9641),
        doubleArrayOf(375.0, 0.26400, 0.35200, -3.5814),
        doubleArrayOf(400.0, 0.27218, 0.35407, -4.3633),
        doubleArrayOf(425.0, 0.28039, 0.35577, -5.3762),
        doubleArrayOf(450.0, 0.28863, 0.35714, -6.7262),
        doubleArrayOf(475.0, 0.29685, 0.35823, -8.5955),
        doubleArrayOf(500.0, 0.30505, 0.35907, -11.324),
        doubleArrayOf(525.0, 0.31320, 0.35968, -15.628),
        doubleArrayOf(550.0, 0.32129, 0.36011, -23.325),
        doubleArrayOf(575.0, 0.32931, 0.36038, -40.770),
        doubleArrayOf(600.0, 0.33724, 0.36051, -116.45),
    )
}
