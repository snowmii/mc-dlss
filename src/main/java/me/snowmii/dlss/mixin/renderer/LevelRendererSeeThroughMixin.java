package me.snowmii.dlss.mixin.renderer;

import com.mojang.blaze3d.pipeline.RenderTarget;
import me.snowmii.dlss.client.ClientRuntime;
import me.snowmii.dlss.render.WorldPhase;
import me.snowmii.dlss.render.ui.UiPhase;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
public class LevelRendererSeeThroughMixin {
	@Inject(method = "executeSeeThrough", at = @At("HEAD"), cancellable = true)
	private void mcDlssExecuteSeeThroughNative(
		final FeatureRenderDispatcher.PreparedFrame preparedFrame,
		final RenderTarget target,
		final CallbackInfo info
	) {
		final WorldPhase worldPhase = ClientRuntime.active().activeWorldPhase();
		if (worldPhase == null || !worldPhase.isOpen()) {
			return;
		}
		final RenderTarget mainTarget = worldPhase.getDestinationTarget();
		if (mainTarget == null) {
			return;
		}
		final UiPhase uiPhase = ClientRuntime.renderLoop().uiPhase();
		if (uiPhase == null) {
			return;
		}
		if (uiPhase.renderSeeThrough(mainTarget, worldPhase.getUnjitteredProjection(), preparedFrame::executeSeeThrough)) {
			info.cancel();
		}
	}
}
