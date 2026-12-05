package me.snowmii.streamline;

import me.snowmii.dlss.api.ImageBinding;

import java.util.Objects;

/**
 * The evaluation images the caller records against.
 *
 * <p>DLSS writes its upscaled result somewhere Minecraft does not render to, and reads camera
 * motion from an image Minecraft has no equivalent of, so both are allocated by the bridge from
 * Minecraft's VMA allocator at the configured dimensions: {@link #motion} at render size, {@link #output} at output size. The
 * colour and depth resources stay Minecraft's - they are the scene target the world already
 * rendered into - which is why only these cross back over the ABI; {@link #rrOutput} is Ray Reconstruction's HDR result.
 *
 * <p>They are reported so the caller can see what it is rendering through, and so releasing
 * them can be driven from above. They are <em>not</em> handed back in for an evaluation: the
 * bridge already holds them, which is why {@link EvaluationRequest} carries only
 * the engine's two.
 */
public record EvaluationImages(
	ImageBinding motion,
	ImageBinding output,
	ImageBinding rrOutput
) {
	public EvaluationImages {
		Objects.requireNonNull(motion, "motion");
		Objects.requireNonNull(output, "output");
		Objects.requireNonNull(rrOutput, "rrOutput");
	}
}