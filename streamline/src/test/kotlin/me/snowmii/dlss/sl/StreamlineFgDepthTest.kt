package me.snowmii.dlss.sl

import me.snowmii.dlss.NativeBridge
import me.snowmii.dlss.api.ImageBinding
import me.snowmii.dlss.bridge.HeadlessVulkanFixture
import me.snowmii.streamline.CameraConstants
import me.snowmii.streamline.Dimensions
import me.snowmii.streamline.EvaluationRequest
import me.snowmii.streamline.FgTagRequest
import me.snowmii.streamline.MotionRequest
import me.snowmii.streamline.Native
import me.snowmii.streamline.PresentTarget
import me.snowmii.streamline.SrTagRequest
import me.snowmii.streamline.StreamlineSession
import me.snowmii.streamline.Vec2
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.lwjgl.vulkan.VK10
import java.nio.file.Path

@NativeBridge
class StreamlineFgDepthTest {
	@Test
	fun `fg accepts both D32_SFLOAT and R32_SFLOAT depths and y-flips R32_SFLOAT into fg_depth`(@TempDir dataPath: Path) {
		SrLiveSession.withLiveSession(dataPath) { bridge, fixture ->
			assumeTrue(
				bridge.isFeatureSupported(StreamlineSession.FEATURE_DLSS_G, fixture.physicalDeviceAddress()) ==
					StreamlineSession.SUCCESS_RESULT,
			)
			val output = Dimensions(2560, 1440)
			val render = bridge.queryOptimalDimensions(output.width(), output.height(), QUALITY_MODE)
			assertEquals(
				StreamlineSession.SUCCESS_RESULT,
				bridge.configureSuperResolution(
					output.width(),
					output.height(),
					render.width(),
					render.height,
					QUALITY_MODE,
					RENDER_PRESET,
				),
			)
			assertEquals(StreamlineSession.SUCCESS_RESULT, bridge.configureFg(3))
			bridge.acquireImages()

			val colorUsage = VK10.VK_IMAGE_USAGE_SAMPLED_BIT or
				VK10.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT or
				VK10.VK_IMAGE_USAGE_TRANSFER_DST_BIT
			val renderColor = fixture.createEngineImage(
				render.width(),
				render.height(),
				VK10.VK_FORMAT_R8G8B8A8_UNORM,
				colorUsage,
				VK10.VK_IMAGE_ASPECT_COLOR_BIT,
			)
			val hudless = fixture.createEngineImage(
				output.width(),
				output.height(),
				VK10.VK_FORMAT_R8G8B8A8_UNORM,
				colorUsage,
				VK10.VK_IMAGE_ASPECT_COLOR_BIT,
			)
			val ui = fixture.createEngineImage(
				output.width(),
				output.height(),
				VK10.VK_FORMAT_R8G8B8A8_UNORM,
				colorUsage,
				VK10.VK_IMAGE_ASPECT_COLOR_BIT,
			)
			val rasterDepth = fixture.createEngineImage(
				render.width(),
				render.height(),
				VK10.VK_FORMAT_D32_SFLOAT,
				VK10.VK_IMAGE_USAGE_SAMPLED_BIT or
					VK10.VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT or
					VK10.VK_IMAGE_USAGE_TRANSFER_DST_BIT,
				VK10.VK_IMAGE_ASPECT_DEPTH_BIT,
			)
			val rayTracedDepth = fixture.createEngineImage(
				render.width(),
				render.height(),
				VK10.VK_FORMAT_R32_SFLOAT,
				VK10.VK_IMAGE_USAGE_SAMPLED_BIT or
					VK10.VK_IMAGE_USAGE_STORAGE_BIT or
					VK10.VK_IMAGE_USAGE_TRANSFER_DST_BIT,
				VK10.VK_IMAGE_ASPECT_COLOR_BIT,
			)

			val halfHeight = render.height() / 2
			val uploadedRayTracedDepth = FloatArray(render.width() * render.height()) { pixel ->
				val y = pixel / render.width()
				if (y < halfHeight) 0.25f else 0.75f
			}
			fixture.uploadR32fImage(rayTracedDepth.image(), render.width(), render.height(), uploadedRayTracedDepth)

			recordFgFrame(
				bridge = bridge,
				fixture = fixture,
				output = output,
				render = render,
				renderColor = renderColor,
				hudless = hudless,
				ui = ui,
				depth = rasterDepth,
				clearDepthValue = 0.5f,
			)
			val fgAfterRaster = bridge.queryFgImages()
			assertEquals(VK10.VK_FORMAT_R32_SFLOAT, fgAfterRaster.depth().format())
			val rasterReadback = fixture.readR32fImage(fgAfterRaster.depth().image(), render.width(), render.height())
			assertEquals(0.5f, rasterReadback[0], 1e-5f)
			assertEquals(0.5f, rasterReadback[rasterReadback.lastIndex], 1e-5f)

			recordFgFrame(
				bridge = bridge,
				fixture = fixture,
				output = output,
				render = render,
				renderColor = renderColor,
				hudless = hudless,
				ui = ui,
				depth = rayTracedDepth,
				clearDepthValue = null,
			)
			val fgAfterRt = bridge.queryFgImages()
			val flippedReadback = fixture.readR32fImage(fgAfterRt.depth().image(), render.width(), render.height())
			assertEquals(0.75f, flippedReadback[0], 1e-5f)
			assertEquals(0.25f, flippedReadback[(render.height() - 1) * render.width()], 1e-5f)

			val stateWithReflexOn = bridge.queryFgState()
			assertEquals(0, stateWithReflexOn.status(), "Expected eDLSSGStatusOk with Reflex on, got $stateWithReflexOn")

			val unsupportedDepth = ImageBinding(rayTracedDepth.view(), rayTracedDepth.image(), VK10.VK_FORMAT_R16_SFLOAT)
			val refuseCmd = fixture.allocateAndBeginCommandBuffer()
			val refuseResult = bridge.tagFrameGenerationResources(
				FgTagRequest(
					refuseCmd.address(),
					unsupportedDepth,
					bindingOf(hudless),
					bindingOf(ui),
				),
			)
			fixture.endSubmitAndWait(refuseCmd)
			assertEquals(0xBAD00005.toInt(), refuseResult)

			val errors = fixture.validationErrorsAbout(
				renderColor.image(),
				hudless.image(),
				ui.image(),
				rasterDepth.image(),
				rayTracedDepth.image(),
				fgAfterRt.depth().image(),
				fgAfterRt.hudless().image(),
				fgAfterRt.ui().image(),
				fgAfterRt.motion().image(),
			)
			assertTrue(errors.isEmpty(), errors.joinToString("\n"))
		}
	}

	private fun recordFgFrame(
		bridge: Native,
		fixture: HeadlessVulkanFixture,
		output: Dimensions,
		render: Dimensions,
		renderColor: HeadlessVulkanFixture.EngineImage,
		hudless: HeadlessVulkanFixture.EngineImage,
		ui: HeadlessVulkanFixture.EngineImage,
		depth: HeadlessVulkanFixture.EngineImage,
		clearDepthValue: Float?,
	) {
		val colorBinding = bindingOf(renderColor)
		val depthBinding = bindingOf(depth)
		val hudlessBinding = bindingOf(hudless)
		val uiBinding = bindingOf(ui)
		val camera = CameraConstants(
			IDENTITY_MATRIX,
			IDENTITY_MATRIX,
			floatArrayOf(0f, 0f, 0f),
			floatArrayOf(1f, 0f, 0f),
			floatArrayOf(0f, 1f, 0f),
			floatArrayOf(0f, 0f, -1f),
			IDENTITY_MATRIX,
			IDENTITY_MATRIX,
			0.05f,
			1000f,
			1.22173f,
			output.width().toFloat() / output.height().toFloat(),
		)

		val cmd = fixture.allocateAndBeginCommandBuffer()
		fixture.recordColorClear(cmd, renderColor.image(), 0.2f, 0.4f, 0.6f, 1.0f)
		fixture.recordColorClear(cmd, ui.image(), 0.0f, 0.0f, 0.0f, 0.0f)
		if (clearDepthValue != null) {
			fixture.recordDepthClear(cmd, depth, clearDepthValue)
		}
		fixture.recordGeneralLayoutBarrier(cmd, renderColor)
		fixture.recordGeneralLayoutBarrier(cmd, ui)
		fixture.recordGeneralLayoutBarrier(cmd, depth)

		assertEquals(
			StreamlineSession.SUCCESS_RESULT,
			bridge.writeMotion(MotionRequest(cmd.address(), depthBinding, IDENTITY_MATRIX.copyOf(), true, render)),
		)
		val fgRequest = FgTagRequest(cmd.address(), depthBinding, hudlessBinding, uiBinding)
		assertEquals(StreamlineSession.SUCCESS_RESULT, bridge.tagFrameGenerationResources(fgRequest))
		assertEquals(
			StreamlineSession.SUCCESS_RESULT,
			bridge.tagSrResources(SrTagRequest(cmd.address(), colorBinding, depthBinding)),
		)
		assertEquals(
			StreamlineSession.SUCCESS_RESULT,
			bridge.evaluateSuperResolution(
				EvaluationRequest.builder()
					.commandBuffer(cmd.address())
					.color(colorBinding)
					.depth(depthBinding)
					.jitter(Vec2(0f, 0f))
					.motionScale(Vec2(1f, 1f))
					.frameTimeMilliseconds(16.67f)
					.resetHistory(true)
					.renderDimensions(render)
					.camera(camera)
					.build(),
			),
		)
		assertEquals(
			StreamlineSession.SUCCESS_RESULT,
			bridge.presentOutput(PresentTarget(cmd.address(), hudless.image(), output)),
		)
		assertEquals(StreamlineSession.SUCCESS_RESULT, bridge.tagFrameGenerationResources(fgRequest))
		fixture.endSubmitAndWait(cmd)
		assertEquals(StreamlineSession.SUCCESS_RESULT, bridge.recordPresentHandoff())
	}

	private fun bindingOf(image: HeadlessVulkanFixture.EngineImage): ImageBinding =
		ImageBinding(image.view(), image.image(), image.format())

	private companion object {
		const val QUALITY_MODE = 2
		const val RENDER_PRESET = 11
		val IDENTITY_MATRIX = floatArrayOf(
			1f, 0f, 0f, 0f,
			0f, 1f, 0f, 0f,
			0f, 0f, 1f, 0f,
			0f, 0f, 0f, 1f,
		)
	}
}
