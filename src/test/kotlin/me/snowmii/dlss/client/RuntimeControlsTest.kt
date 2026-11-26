package me.snowmii.dlss.client
import me.snowmii.streamline.StreamlineSessionTestDouble
import me.snowmii.dlss.api.ImageBinding
import me.snowmii.streamline.EvaluationRequest
import me.snowmii.streamline.PresentTarget
import me.snowmii.streamline.MotionRequest
import me.snowmii.streamline.StreamlineSession
import me.snowmii.dlss.DlssSession
import me.snowmii.dlss.DlssStartupConfig
import me.snowmii.dlss.SRMode
import me.snowmii.streamline.Dimensions
import me.snowmii.dlss.DlssSessionState
import me.snowmii.dlss.streamline.LifecycleAdapter
import me.snowmii.dlss.render.RenderRuntime
import me.snowmii.dlss.render.WorldPhase
import me.snowmii.dlss.render.SceneTarget
import me.snowmii.streamline.EvaluationImages
import me.snowmii.streamline.FgState
import me.snowmii.streamline.FrameTimings
import me.snowmii.dlss.render.DlssCameraSample
import me.snowmii.dlss.render.DlssFrameMotion
import me.snowmii.dlss.readout.SessionReadout

import com.mojang.renderpearl.api.GpuFormat
import com.mojang.blaze3d.pipeline.RenderTarget
import org.joml.Matrix4f
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path

class RuntimeControlsTest {
	private val output = Dimensions(2560, 1440)
	private val mainTarget = HeadlessRenderTarget(output.width, output.height)

	@Test
	fun `enabling FG promotes stored Reflex Off to On on Streamline and restores it when FG turns off`() {
		val fixture = fixture()
		val savedReflex = ModConfig.user.reflexMode
		try {
			fixture.frame()
			fixture.native.reflexModes.clear()
			fixture.controls.setReflexMode(me.snowmii.dlss.ReflexMode.OFF)
			assertEquals(me.snowmii.dlss.ReflexMode.OFF, fixture.controls.effectiveReflexMode)

			fixture.controls.toggleFrameGeneration()
			assertEquals(me.snowmii.dlss.ReflexMode.ON, fixture.controls.effectiveReflexMode)
			assertTrue(fixture.announced.last().contains("reflex on"), fixture.announced.last())

			fixture.controls.cycleReflexMode()
			assertEquals(me.snowmii.dlss.ReflexMode.BOOST, fixture.controls.effectiveReflexMode)
			fixture.controls.cycleReflexMode()
			assertEquals(me.snowmii.dlss.ReflexMode.ON, fixture.controls.effectiveReflexMode)

			fixture.controls.setReflexMode(me.snowmii.dlss.ReflexMode.OFF)
			fixture.controls.toggleFrameGeneration()
			assertEquals(me.snowmii.dlss.ReflexMode.OFF, fixture.controls.effectiveReflexMode)
			assertEquals(
				listOf(
					me.snowmii.dlss.ReflexMode.OFF.sdkValue,
					me.snowmii.dlss.ReflexMode.ON.sdkValue,
					me.snowmii.dlss.ReflexMode.BOOST.sdkValue,
					me.snowmii.dlss.ReflexMode.ON.sdkValue,
					me.snowmii.dlss.ReflexMode.ON.sdkValue,
					me.snowmii.dlss.ReflexMode.OFF.sdkValue,
				),
				fixture.native.reflexModes,
			)
		} finally {
			ModConfig.user.reflexMode = savedReflex
		}
	}

	@Test
	fun `a refused Reflex change keeps the active mode and saved preference`() {
		val fixture = fixture()
		fixture.frame()
		val previous = fixture.controls.reflexMode
		val saved = ModConfig.user.reflexMode
		val next = me.snowmii.dlss.ReflexMode.entries.first { it != previous }
		fixture.native.reflexResult = 0xBAD00005.toInt()
		fixture.controls.setReflexMode(next)
		assertEquals(previous, fixture.controls.reflexMode)
		assertEquals(saved, ModConfig.user.reflexMode)
		assertEquals(DlssSessionState.READY, fixture.session.state)
	}

	@Test
	fun `switching DLSS off returns the world to full resolution and back on resumes it`() {
		val fixture = fixture()

		assertEquals(1280, fixture.frame().width, "the session starts on its configured mode")

		fixture.controls.toggleEnabled()
		assertSame(mainTarget, fixture.frame(), "a switched-off session renders Minecraft's own target")
		assertSame(mainTarget, fixture.frame(), "and keeps rendering it")
		assertTrue(fixture.released > 0, "the low-resolution target must not stay allocated")

		fixture.controls.toggleEnabled()
		assertEquals(1280, fixture.frame().width, "switching back on resumes the DLSS route")
	}

	@Test
	fun `every control that frees a GPU resource waits for the frames still reading it`() {
		val fixture = fixture()

		fixture.frame()
		fixture.events.clear()

		fixture.controls.cycleQualityMode()
		fixture.frame()
		fixture.controls.toggleEnabled()
		fixture.frame()

		assertTrue(fixture.events.contains("release-target"), "the target must actually be released")
		fixture.events.forEachIndexed { index, event ->
			if (event == "release-target") {
				assertEquals(
					"wait-device-idle",
					fixture.events.getOrNull(index - 1),
					"a release that is not preceded by a device wait frees an image the queued " +
						"frames still read, which loses the device: ${fixture.events}",
				)
			}
		}
	}

	@Test
	fun `a session switched off before its first frame never initializes NGX`() {
		val fixture = fixture()

		fixture.controls.toggleEnabled()
		repeat(3) { fixture.frame() }

		assertEquals(0, fixture.native.initializeCalls)
		assertEquals(DlssSessionState.WAITING_FOR_VULKAN, fixture.session.state)
	}

	@Test
	fun `cycling the quality mode changes the internal resolution and leaves the output alone`() {
		val fixture = fixture()

		val before = fixture.frame()
		assertEquals(1280, before.width)

		fixture.controls.cycleQualityMode()
		val after = fixture.frame()

		assertNotEquals(before.width, after.width, "a mode change must change the internal resolution")
		assertEquals(fixture.native.renderFor(fixture.runtime.qualityMode).width, after.width)
		assertEquals(output, fixture.runtime.config.outputDimensions, "the output size is fixed")
		assertEquals(output.width, mainTarget.width, "Minecraft's own target is never resized")
	}

	@Test
	fun `a mode change rebuilds every piece of state sized from the render dimensions`() {
		val fixture = fixture()

		fixture.frame()
		fixture.frame()
		assertFalse(fixture.motion!!.reset, "two continuous frames accumulate")

		fixture.controls.cycleQualityMode()
		fixture.frame()

		assertEquals(fixture.runtime.dlssRenderDimensions, fixture.native.lastConfiguredRender)
		assertTrue(fixture.motion!!.reset, "history cannot carry across a resolution change")
		assertTrue(fixture.released > 0, "the scene target is released rather than reused at the old size")
	}

	@Test
	fun `cycling the preset re-configures without changing the internal resolution`() {
		val fixture = fixture()

		val before = fixture.frame()
		val presetBefore = fixture.runtime.renderPreset

		fixture.controls.cyclePreset()
		val after = fixture.frame()

		assertNotEquals(presetBefore, fixture.runtime.renderPreset)
		assertEquals(before.width, after.width, "a preset change is not a resolution change")
		assertEquals(fixture.runtime.renderPreset.sdkValue, fixture.native.lastConfiguredPreset)
	}

	@Test
	fun `a mode change leaves the preset alone`() {
		val fixture = fixture()
		fixture.frame()
		val preset = fixture.runtime.renderPreset

		fixture.controls.cycleQualityMode()
		assertEquals(preset, fixture.runtime.renderPreset)

		fixture.controls.cyclePreset()
		val chosen = fixture.runtime.renderPreset
		fixture.controls.cycleQualityMode()
		assertEquals(chosen, fixture.runtime.renderPreset)
	}

	@Test
	fun `a refused reconfiguration leaves the session on what it was already running`() {
		val fixture = fixture()

		fixture.frame()
		val mode = fixture.runtime.qualityMode
		val preset = fixture.runtime.renderPreset
		val dimensions = fixture.runtime.dlssRenderDimensions

		fixture.native.configureResult = 0xBAD00005.toInt()
		fixture.controls.cycleQualityMode()

		assertEquals(mode, fixture.runtime.qualityMode)
		assertEquals(preset, fixture.runtime.renderPreset)
		assertEquals(dimensions, fixture.runtime.dlssRenderDimensions)
		assertTrue(
			fixture.announced.last().startsWith("DLSS kept ${mode.propertyValue}/${preset.propertyValue};"),
			"the reviewer must be told the frames did not change: ${fixture.announced.last()}",
		)
	}

	@Test
	fun `every readout names the mode, preset, internal resolution, and output resolution`() {
		val fixture = fixture()
		fixture.frame()

		fixture.controls.cycleQualityMode()
		val readout = fixture.announced.last()

		assertTrue(readout.contains("mode ${fixture.runtime.qualityMode.propertyValue}"), readout)
		assertTrue(readout.contains("preset ${fixture.runtime.renderPreset.propertyValue}"), readout)
		assertTrue(readout.contains("internal ${fixture.runtime.dlssRenderDimensions}"), readout)
		assertTrue(readout.contains("output $output"), readout)

		fixture.controls.toggleEnabled()
		assertTrue(fixture.announced.last().startsWith("DLSS off"), fixture.announced.last())
	}

	@Test
	fun `fps line reuses world-frame FG state without re-polling Streamline and clears when FG turns off`() {
		val fixture = fixture()
		fixture.native.fgState = FgState(0, 2, 1L, 0L)
		fixture.controls.setFrameGenerationEnabled(true)
		fixture.frame()
		assertEquals(1, fixture.native.fgStateQueries)

		val formatted = fixture.controls.formatFpsLine("234 fps T: inf (immediate) @280Hz", 234)
		assertEquals("468 fps (2x 234) T: inf (immediate) @280Hz", formatted)
		assertEquals(1, fixture.native.fgStateQueries)

		fixture.controls.setFrameGenerationEnabled(false)
		assertEquals(
			"234 fps T: inf (immediate) @280Hz",
			fixture.controls.formatFpsLine("234 fps T: inf (immediate) @280Hz", 234),
		)
	}

	private fun fixture() = Fixture()

	private inner class Fixture {
		val diagnostics = mutableListOf<String>()
		val announced = mutableListOf<String>()
		val events = mutableListOf<String>()
		val native = ModeScalingFakeNative().apply { log = events::add }
		var released = 0
		var motion: DlssFrameMotion? = null
		private var now = 0L

		val session = DlssSession(
			DlssStartupConfig(
				enabled = true,
				qualityMode = SRMode.QUALITY,
				outputDimensions = output,
				sdkPath = null,
				nativeLibraryPath = null,
				dataPath = null,
				warnings = emptyList(),
			),
			diagnostics::add,
		)

		private val adapter = LifecycleAdapter(session, native)

		val runtime = RenderRuntime(
			session = session,
			sceneTarget = SceneTarget(
				allocate = { width, height -> HeadlessRenderTarget(width, height) },
				release = {
					released++
					events.add("release-target")
				},
			),
			startup = { adapter.initialize(1L, 2L, 3L, Path.of("sdk"), Path.of("data")) },
			clock = {
				now += 16_000_000L
				now
			},
			bridge = adapter,
		)

		val controls = RuntimeControls(runtime, announced::add)

		private val phase = WorldPhase(
			runtime = runtime,
			present = { _, _ -> },
			onWorldTargetChanged = {},
			readout = SessionReadout(diagnostics::add),
		)

		fun frame(target: RenderTarget = mainTarget): RenderTarget {
			phase.prepare(true, target, camera())
			val resolved = phase.begin(true, target)
			motion = runtime.activeMotion
			phase.end()
			return resolved
		}

		private fun camera() = DlssCameraSample(
			projection = Matrix4f().perspective(1.2f, 16f / 9f, 0.05f, 1000f),
			viewRotation = Matrix4f(),
			cameraX = 0.0,
			cameraY = 64.0,
			cameraZ = 0.0,
		)
	}

	private class HeadlessRenderTarget(width: Int, height: Int) : RenderTarget("fake", GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT) {
		init {
			this.width = width
			this.height = height
		}

		override fun createBuffers(width: Int, height: Int) {
			this.width = width
			this.height = height
		}

		override fun destroyBuffers() = Unit
	}

	private class ModeScalingFakeNative : StreamlineSessionTestDouble() {
		var reflexResult = StreamlineSession.SUCCESS_RESULT
		val reflexModes = mutableListOf<Int>()
		var fgState: FgState? = null
		var fgStateQueries = 0
		override fun queryFgState(): FgState {
			val state = fgState ?: return super.queryFgState()
			fgStateQueries++
			return state
		}
		override fun setReflexMode(mode: Int): Int {
			if (reflexResult == StreamlineSession.SUCCESS_RESULT) {
				reflexModes += mode
			}
			return reflexResult
		}
		var initializeCalls = 0
		var releaseImageCalls = 0
		var waitDeviceIdleCalls = 0

		var log: ((String) -> Unit)? = null
		var configureResult = StreamlineSession.SUCCESS_RESULT
		var lastConfiguredRender: Dimensions? = null
		var lastConfiguredPreset: Int? = null

		fun renderFor(mode: SRMode): Dimensions = when (mode) {
			SRMode.DLAA -> Dimensions(2560, 1440)
			SRMode.QUALITY -> Dimensions(1280, 720)
			SRMode.BALANCED -> Dimensions(1485, 835)
			SRMode.PERFORMANCE -> Dimensions(1706, 960)
			SRMode.ULTRA_PERFORMANCE -> Dimensions(853, 480)
		}

		override fun initialize(
			vkInstance: Long,
			vkPhysicalDevice: Long,
			vkDevice: Long,
			sdkPath: Path,
			dataPath: Path,
		): Int {
			initializeCalls++
			return StreamlineSession.SUCCESS_RESULT
		}

		override fun queryOptimalDimensions(
			outputWidth: Int,
			outputHeight: Int,
			qualityMode: Int,
		): Dimensions = renderFor(SRMode.entries.first { it.sdkValue == qualityMode })

		override fun configureSuperResolution(
			outputWidth: Int,
			outputHeight: Int,
			renderWidth: Int,
			renderHeight: Int,
			qualityMode: Int,
			renderPreset: Int,
		): Int {
			if (configureResult != StreamlineSession.SUCCESS_RESULT) {
				return configureResult
			}
			lastConfiguredRender = Dimensions(renderWidth, renderHeight)
			lastConfiguredPreset = renderPreset
			return StreamlineSession.SUCCESS_RESULT
		}

		override fun acquireImages() = EvaluationImages(
			ImageBinding(0x1002, 0x1001, 83),
			ImageBinding(0x2002, 0x2001, 37),
		)

		override fun releaseImages(): Int {
			releaseImageCalls++
			log?.invoke("release-images")
			return StreamlineSession.SUCCESS_RESULT
		}

		override fun frameTimings(): FrameTimings? = null

		override fun waitDeviceIdle(): Int {
			waitDeviceIdleCalls++
			log?.invoke("wait-device-idle")
			return StreamlineSession.SUCCESS_RESULT
		}

		override fun writeMotion(request: MotionRequest): Int = StreamlineSession.SUCCESS_RESULT

		override fun presentOutput(target: PresentTarget): Int = StreamlineSession.SUCCESS_RESULT

		override fun evaluateSuperResolution(request: EvaluationRequest): Int = StreamlineSession.SUCCESS_RESULT
	}
}
