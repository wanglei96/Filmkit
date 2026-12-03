package com.filmkit.app.camera
import java.io.File
import org.junit.Assert.*
import org.junit.Test
class M9ColorTransformTest {
 @Test fun whiteAndBridgeMatchIndependentDoubleReference() {
  val asset=File("src/test/resources/digital/m9-firmware.fkd").readBytes()
  val calibration=M9ColorTransform.Calibration(
doubleArrayOf(0.6668,-0.1589,-0.0857,-0.5739,1.3898,0.143,-0.1379,0.2652,0.6036),doubleArrayOf(1.5315,-0.4696,-0.2151,-0.4762,1.4453,0.0067,-0.0717,0.2387,0.233),21,17,doubleArrayOf(1.01,0.01,0.0,0.002,0.99,0.003,0.0,-0.004,1.02),doubleArrayOf(0.99,0.0,0.008,0.003,1.02,-0.002,0.001,0.004,0.98))
  assertArrayEquals(doubleArrayOf(0.3127,0.32899999999999996), M9ColorTransform.sceneWhite(calibration,doubleArrayOf(0.41426234893617003,1.0406411218844984,0.841784582006079)),2e-10)
  assertArrayEquals(doubleArrayOf(0.8417504847656457,0.045421610047315264,0.11267481729749267,0.06314926344295746,0.7273695196488096,0.20958673860105392,-0.014654468834073859,0.2353601497517853,0.7795814864812958), M9ColorTransform.workingToCamera(asset,doubleArrayOf(0.3127,0.329)),2e-10)
  assertArrayEquals(doubleArrayOf(0.3457,0.35849999999999993), M9ColorTransform.sceneWhite(calibration,doubleArrayOf(0.5357110303717234,0.9975959392246316,0.5970099077475017)),2e-10)
  assertArrayEquals(doubleArrayOf(0.8478206951731586,0.05631073588061416,0.0957089571977446,0.07340099366234876,0.7499027757703709,0.1767895821001058,-0.010744146482954449,0.2668807370668101,0.7441395580283654), M9ColorTransform.workingToCamera(asset,doubleArrayOf(0.3457,0.3585)),2e-10)
  assertArrayEquals(doubleArrayOf(0.44757143847985953,0.4074506792361573), M9ColorTransform.sceneWhite(calibration,doubleArrayOf(1.124793767395941,0.9456382944419272,0.2432007639515746)),2e-10)
  assertArrayEquals(doubleArrayOf(0.8431644143367294,0.10995098677934614,0.046712746887806245,0.11737672497184141,0.7775459530693682,0.10513766369662304,0.03837461283248951,0.34418278190766843,0.6176689706193123), M9ColorTransform.workingToCamera(asset,doubleArrayOf(0.44757,0.40745)),2e-10)
  assertArrayEquals(doubleArrayOf(0.25,0.25), M9ColorTransform.sceneWhite(calibration,doubleArrayOf(0.36767099999999986,1.1478554,1.4217499999999998)),2e-10)
  assertArrayEquals(doubleArrayOf(0.7723419645876602,0.002284320084375325,0.22527258338628559,0.048007457150101476,0.6211770980351989,0.33095921612307533,-0.005444730979945975,0.13666339252153525,0.8690906499064455), M9ColorTransform.workingToCamera(asset,doubleArrayOf(0.25,0.25)),2e-10)
  assertArrayEquals(doubleArrayOf(0.3996493434261738,0.3675522141537275), M9ColorTransform.sceneWhite(calibration,doubleArrayOf(0.8458422663777977,0.9467044330311146,0.3660108708352225)),2e-10)
  assertArrayEquals(doubleArrayOf(0.8337866532754583,0.091601506344448,0.0744504920885488,0.09688039908497263,0.7553277469470827,0.1478701771195444,0.007912847511888262,0.28394800010797455,0.7083998109434382), M9ColorTransform.workingToCamera(asset,doubleArrayOf(0.4,0.38)),2e-10)
 }
 @Test fun directM9BindsCameraDomainWithoutChangingWhiteBalanceOrOtherEngines() {
  val bytes=File("src/test/resources/digital/m9-firmware.fkd").readBytes()
  val selection=CameraRenderCapture(3,"leica_m9","M9","sha","",bytes,byteArrayOf(),doubleArrayOf(1.0,.7,.35))
  val source=floatArrayOf(1.2f,.1f,-.3f, -.1f,1.3f,-.2f, .1f,-.4f,1.3f)
  val neutral=floatArrayOf(.48f,1f,.69f)
  val meta=RenderClient.RawFrameMeta(1,FloatArray(4){64f},1023,neutral,source)
  val bound=selection.withFrame(meta)
  assertEquals(12,bound.options.size)
  assertEquals(2.0,bound.options[0],0.0)
  assertArrayEquals(doubleArrayOf(1.0,.7,.35),selection.options,0.0)
  val identity=doubleArrayOf(1.0,0.0,0.0, 0.0,1.0,0.0, 0.0,0.0,1.0)
  assertArrayEquals(identity,bound.options.copyOfRange(3,12),0.0)
  assertArrayEquals(identity.map{it.toFloat()}.toFloatArray(),bound.inputColorMatrix(source),0f)
  assertSame(source,meta.ccm)
  assertArrayEquals(floatArrayOf(.48f,1f,.69f),meta.neutral,0f)
  assertArrayEquals(bound.options,bound.withFrame(meta).options,0.0)
  val first=bound.inputColorMatrix(source);first[0]=99f
  assertEquals(1f,bound.inputColorMatrix(source)[0],0f)
  assertTrue(runCatching { selection.withFrame(RenderClient.RawFrameMeta(1,FloatArray(4),1023,
      floatArrayOf(0f,1f,1f),source)) }.isFailure)
  for(other in listOf(
      CameraRenderCapture(2,"film","Film","sha","",bytes,byteArrayOf(),doubleArrayOf(1.0,.7,.35)),
      CameraRenderCapture(3,"lut","LUT","sha","",byteArrayOf(70,75,68,49),byteArrayOf(),doubleArrayOf(1.0,.7,.35)))) {
   assertSame(other,other.withFrame(meta))
   assertSame(source,other.inputColorMatrix(source))
  }
 }
}
