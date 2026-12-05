package me.snowmii.dlss.render.fg
import me.snowmii.streamline.Dimensions
import me.snowmii.dlss.client.RuntimeControls
import me.snowmii.dlss.render.RenderRuntime
import me.snowmii.dlss.render.SceneTarget
import me.snowmii.dlss.DlssSession
import me.snowmii.dlss.DlssStartupConfig
import me.snowmii.dlss.ReflexMode
import me.snowmii.dlss.SRMode
import com.mojang.renderpearl.api.GpuFormat
import com.mojang.blaze3d.pipeline.RenderTarget
import me.snowmii.dlss.render.FgSurfacePolicy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FgSwapchainReconfigureTest {
	@Test
	fun `a mode transition invalidates the surface configuration exactly once`() {
		val policy = FgSurfacePolicy(invalidateSurfaceConfiguration = { invalidations++ })

		assertTrue(policy.setFrameGenerationActive(true), "switching on is a transition")
		assertFalse(policy.setFrameGenerationActive(true), "switching on again is not")
		assertTrue(policy.setFrameGenerationActive(false), "switching off is a transition")
		assertFalse(policy.setFrameGenerationActive(false), "switching off again is not")

		assertEquals(
			2,
			invalidations,
			"each transition must invalidate the surface configuration exactly once, " +
				"and a call that changes nothing must invalidate nothing",
		)
	}

	@Test
	fun `the reconfigure vsync read is false while FG is active and the stored value survives an FG on-off cycle`() {
		val policy = FgSurfacePolicy()

		assertEquals(true, policy.effectiveVsyncEnabled(true), "FG off reads the stored value")

		policy.setFrameGenerationActive(true)
		assertEquals(false, policy.effectiveVsyncEnabled(true), "FG on reads vsync false")
		assertEquals(false, policy.effectiveVsyncEnabled(false), "and false stays false")

		policy.setFrameGenerationActive(false)
		assertEquals(
			true,
			policy.effectiveVsyncEnabled(true),
			"the stored value must survive an FG on/off cycle untouched",
		)
	}

	@Test
	fun `the swapchain minimum image count meets the declared back buffers while FG is active`() {
		val policy = FgSurfacePolicy()

		assertEquals(3, policy.minImageCount(3), "FG off passes Minecraft's count through")
		assertEquals(5, policy.minImageCount(5), "and never raises it")

		policy.setFrameGenerationActive(true)
		val baseRequired = policy.requiredSwapchainImages
		assertTrue(policy.minImageCount(1) >= baseRequired)
		assertEquals(baseRequired + 2, policy.minImageCount(baseRequired + 2), "a larger Minecraft count is never lowered")
	}

	@Test
	fun `the declared back buffers grow with the multiplier`() {
		val policy = FgSurfacePolicy()
		policy.setFrameGenerationActive(true)

		val count2x = policy.requiredSwapchainImages
		policy.numFramesToGenerate = 2
		val count3x = policy.requiredSwapchainImages
		assertTrue(count3x > count2x)
		assertTrue(policy.minImageCount(1) >= count3x)
		policy.numFramesToGenerate = 3
		assertTrue(policy.requiredSwapchainImages > count3x)

		policy.setFrameGenerationActive(false)
		assertEquals(3, policy.minImageCount(3), "FG off restores Minecraft's count at any multiplier")
	}

	@Test
	fun `a runtime without a policy starts FG off with vanilla surface reads`() {
		val runtime = RenderRuntime(
			session = session(),
			sceneTarget = SceneTarget(
				allocate = { _, _ -> HeadlessRenderTarget() },
				release = {},
			),
			startup = { null },
		)

		assertFalse(runtime.frameGeneration.effective, "FG starts off")
		assertEquals(true, runtime.frameGeneration.effectiveVsyncEnabled(true), "the reconfigure reads the stored vsync")
		assertEquals(3, runtime.frameGeneration.minImageCount(3), "the swapchain keeps Minecraft's count")
	}

	@Test
	fun `toggling frame generation through the controls switches the policy and invalidates once per transition`() {
		val runtime = RenderRuntime(
			session = session(),
			sceneTarget = SceneTarget(
				allocate = { _, _ -> HeadlessRenderTarget() },
				release = {},
			),
			startup = { null },
			frameGeneration = FgSurfacePolicy(invalidateSurfaceConfiguration = { invalidations++ }),
		)
		val controls = RuntimeControls(runtime, announced::add)

		controls.toggleFrameGeneration()
		assertTrue(runtime.frameGeneration.effective, "the controls switch FG on")
		assertEquals(1, invalidations, "one transition invalidates exactly once")

		controls.toggleFrameGeneration()
		assertFalse(runtime.frameGeneration.effective, "the controls switch FG back off")
		assertEquals(2, invalidations, "a second transition invalidates exactly once more")

		assertEquals(
			true,
			runtime.frameGeneration.effectiveVsyncEnabled(true),
			"the stored vsync read is back to the stored value after the cycle",
		)
	}

	@Test
	fun `effective Reflex promotes Off to On while FG is active and drops Off from the cycle`() {
		val policy = FgSurfacePolicy()

		assertEquals(ReflexMode.OFF, policy.effectiveReflexMode(ReflexMode.OFF))
		assertEquals(ReflexMode.entries.toList(), policy.availableReflexModes().toList())

		policy.setFrameGenerationActive(true)
		assertEquals(ReflexMode.ON, policy.effectiveReflexMode(ReflexMode.OFF))
		assertEquals(ReflexMode.BOOST, policy.effectiveReflexMode(ReflexMode.BOOST))
		assertEquals(listOf(ReflexMode.ON, ReflexMode.BOOST), policy.availableReflexModes().toList())

		policy.setFrameGenerationActive(false)
		assertEquals(ReflexMode.OFF, policy.effectiveReflexMode(ReflexMode.OFF))
		assertEquals(ReflexMode.entries.toList(), policy.availableReflexModes().toList())
	}

	private var invalidations = 0
	private val announced = mutableListOf<String>()

	private fun session() = DlssSession(
		DlssStartupConfig(
			enabled = true,
			qualityMode = SRMode.QUALITY,
			outputDimensions = Dimensions(2560, 1440),
			sdkPath = null,
			nativeLibraryPath = null,
			dataPath = null,
			warnings = emptyList(),
		),
	)

	private class HeadlessRenderTarget : RenderTarget("fake", GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT) {
		override fun createBuffers(width: Int, height: Int) {
			this.width = width
			this.height = height
		}

		override fun destroyBuffers() = Unit
	}
}
