package me.snowmii.streamline;

import me.snowmii.dlss.api.ImageBinding;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.util.vma.VmaAllocationInfo;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageViewCreateInfo;

import java.lang.foreign.MemorySegment;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * The evaluation images and motion probe buffer the native bridge borrows, allocated from the
 * device's VMA allocator. The table of sizes, formats and usages is the one mc_dlss.h documents
 * for mc_dlss_bind_images; the bridge checks every format when they are bound.
 */
final class EvaluationResources {
	/** MC_DLSS_MOTION_PROBE_BYTES in mc_dlss.h: a three-slot ring of four floats. */
	static final long MOTION_PROBE_BYTES = 3L * 4L * Float.BYTES;

	private static final int MOTION_FORMAT = VK10.VK_FORMAT_R16G16_SFLOAT;
	private static final int OUTPUT_FORMAT = VK10.VK_FORMAT_R8G8B8A8_UNORM;
	private static final int RR_OUTPUT_FORMAT = VK10.VK_FORMAT_R16G16B16A16_SFLOAT;
	private static final int FG_DEPTH_FORMAT = VK10.VK_FORMAT_R32_SFLOAT;
	private static final int TRANSFER = VK10.VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK10.VK_IMAGE_USAGE_TRANSFER_DST_BIT;

	record Image(long image, long allocation, long view, int format) {
		ImageBinding binding() {
			return new ImageBinding(view, image, format);
		}
	}

	private final VkDevice device;
	private final long vma;
	private final Dimensions output;
	private final Dimensions render;
	private final List<Image> images = new ArrayList<>();
	private long probeBuffer;
	private long probeAllocation;
	private long probeMapped;

	private EvaluationResources(final VkDevice device, final long vma, final Dimensions output, final Dimensions render) {
		this.device = device;
		this.vma = vma;
		this.output = output;
		this.render = render;
	}

	static EvaluationResources allocate(
		final VkDevice device,
		final long vma,
		final Dimensions output,
		final Dimensions render
	) {
		final EvaluationResources resources = new EvaluationResources(device, vma, output, render);
		try {
			resources.createImage(render, MOTION_FORMAT, VK10.VK_IMAGE_USAGE_STORAGE_BIT | VK10.VK_IMAGE_USAGE_SAMPLED_BIT
				| VK10.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | TRANSFER, VK10.VK_IMAGE_ASPECT_COLOR_BIT);
			resources.createImage(output, OUTPUT_FORMAT, VK10.VK_IMAGE_USAGE_STORAGE_BIT | VK10.VK_IMAGE_USAGE_SAMPLED_BIT
				| TRANSFER, VK10.VK_IMAGE_ASPECT_COLOR_BIT);
			resources.createImage(output, RR_OUTPUT_FORMAT, VK10.VK_IMAGE_USAGE_STORAGE_BIT
				| VK10.VK_IMAGE_USAGE_SAMPLED_BIT, VK10.VK_IMAGE_ASPECT_COLOR_BIT);
			resources.createImage(render, FG_DEPTH_FORMAT, VK10.VK_IMAGE_USAGE_STORAGE_BIT
				| VK10.VK_IMAGE_USAGE_SAMPLED_BIT | TRANSFER, VK10.VK_IMAGE_ASPECT_COLOR_BIT);
			resources.createImage(output, OUTPUT_FORMAT, VK10.VK_IMAGE_USAGE_SAMPLED_BIT | TRANSFER,
				VK10.VK_IMAGE_ASPECT_COLOR_BIT);
			resources.createImage(output, OUTPUT_FORMAT, VK10.VK_IMAGE_USAGE_SAMPLED_BIT | TRANSFER,
				VK10.VK_IMAGE_ASPECT_COLOR_BIT);
			resources.createImage(render, MOTION_FORMAT, VK10.VK_IMAGE_USAGE_STORAGE_BIT | VK10.VK_IMAGE_USAGE_SAMPLED_BIT
				| VK10.VK_IMAGE_USAGE_TRANSFER_SRC_BIT, VK10.VK_IMAGE_ASPECT_COLOR_BIT);
			resources.createProbe();
			return resources;
		} catch (RuntimeException error) {
			resources.destroy();
			throw error;
		}
	}

	boolean matches(final Dimensions output, final Dimensions render) {
		return this.output.equals(output) && this.render.equals(render);
	}

	EvaluationImages evaluationImages() {
		return new EvaluationImages(images.get(0).binding(), images.get(1).binding(), images.get(2).binding());
	}

	/** The seven images in McDlssEvaluationResources field order. */
	List<ImageBinding> bindings() {
		return images.stream().map(Image::binding).toList();
	}

	long probeBuffer() {
		return probeBuffer;
	}

	MemorySegment probeMapped() {
		return MemorySegment.ofAddress(probeMapped);
	}

	void destroy() {
		for (final Image image : images) {
			VK10.vkDestroyImageView(device, image.view(), null);
			Vma.vmaDestroyImage(vma, image.image(), image.allocation());
		}
		images.clear();
		if (probeBuffer != 0L) {
			Vma.vmaDestroyBuffer(vma, probeBuffer, probeAllocation);
			probeBuffer = 0L;
			probeAllocation = 0L;
			probeMapped = 0L;
		}
	}

	private void createImage(final Dimensions size, final int format, final int usage, final int aspect) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			final VkImageCreateInfo info = VkImageCreateInfo.calloc(stack)
				.sType$Default()
				.imageType(VK10.VK_IMAGE_TYPE_2D)
				.format(format)
				.mipLevels(1)
				.arrayLayers(1)
				.samples(VK10.VK_SAMPLE_COUNT_1_BIT)
				.tiling(VK10.VK_IMAGE_TILING_OPTIMAL)
				.usage(usage)
				.sharingMode(VK10.VK_SHARING_MODE_EXCLUSIVE)
				.initialLayout(VK10.VK_IMAGE_LAYOUT_UNDEFINED);
			info.extent().set(size.width(), size.height(), 1);
			final VmaAllocationCreateInfo placement = VmaAllocationCreateInfo.calloc(stack)
				.usage(Vma.VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE);
			final LongBuffer image = stack.mallocLong(1);
			final PointerBuffer allocation = stack.mallocPointer(1);
			check(Vma.vmaCreateImage(vma, info, placement, image, allocation, null), "vmaCreateImage");

			final VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack)
				.sType$Default()
				.image(image.get(0))
				.viewType(VK10.VK_IMAGE_VIEW_TYPE_2D)
				.format(format);
			viewInfo.subresourceRange().set(aspect, 0, 1, 0, 1);
			final LongBuffer view = stack.mallocLong(1);
			final int viewResult = VK10.vkCreateImageView(device, viewInfo, null, view);
			if (viewResult != VK10.VK_SUCCESS) {
				Vma.vmaDestroyImage(vma, image.get(0), allocation.get(0));
				check(viewResult, "vkCreateImageView");
			}
			images.add(new Image(image.get(0), allocation.get(0), view.get(0), format));
		}
	}

	private void createProbe() {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			final VkBufferCreateInfo info = VkBufferCreateInfo.calloc(stack)
				.sType$Default()
				.size(MOTION_PROBE_BYTES)
				.usage(VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT)
				.sharingMode(VK10.VK_SHARING_MODE_EXCLUSIVE);
			final VmaAllocationCreateInfo placement = VmaAllocationCreateInfo.calloc(stack)
				.usage(Vma.VMA_MEMORY_USAGE_AUTO)
				.flags(Vma.VMA_ALLOCATION_CREATE_HOST_ACCESS_RANDOM_BIT | Vma.VMA_ALLOCATION_CREATE_MAPPED_BIT)
				.requiredFlags(VK10.VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK10.VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
			final LongBuffer buffer = stack.mallocLong(1);
			final PointerBuffer allocation = stack.mallocPointer(1);
			final VmaAllocationInfo allocationInfo = VmaAllocationInfo.calloc(stack);
			check(Vma.vmaCreateBuffer(vma, info, placement, buffer, allocation, allocationInfo), "vmaCreateBuffer");
			probeBuffer = buffer.get(0);
			probeAllocation = allocation.get(0);
			probeMapped = allocationInfo.pMappedData();
		}
	}

	private static void check(final int result, final String call) {
		if (result != VK10.VK_SUCCESS) {
			throw new StreamlineException("acquire-images", result,
				new IllegalStateException(call + " failed with VkResult " + result));
		}
	}
}
