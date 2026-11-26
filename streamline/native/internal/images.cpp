#include "internal/images.h"
#include "internal/motion.h"

#include "internal/tonemap.h"

namespace mc_dlss {
namespace {

bool bind_image(const McDlssImage& source, const VkFormat expected, DlssBoundImage& target) noexcept {
    if (source.view == 0 || source.image == 0 || source.format != static_cast<uint32_t>(expected)) {
        return false;
    }
    target.image = from_uint64<VkImage>(source.image);
    target.view = from_uint64<VkImageView>(source.view);
    target.layout = VK_IMAGE_LAYOUT_UNDEFINED;
    return true;
}

}

int32_t bind_images(const McDlssEvaluationResources& resources) noexcept {
    if (!valid_dimensions(g_state.outputWidth, g_state.outputHeight, g_state.renderWidth,
                          g_state.renderHeight)) {
        return kInvalidParameter;
    }
    release_images();
    const bool bound = bind_image(resources.motion, kMotionFormat, g_state.motionImage) &&
                       bind_image(resources.output, kOutputFormat, g_state.outputImage) &&
                       bind_image(resources.rr_output, kRrOutputFormat, g_state.rrOutputImage) &&
                       bind_image(resources.fg_depth, kFgDepthFormat, g_state.fgDepthImage) &&
                       bind_image(resources.fg_hudless, kOutputFormat, g_state.fgHudlessImage) &&
                       bind_image(resources.fg_ui, kOutputFormat, g_state.fgUiImage) &&
                       bind_image(resources.fg_motion, kMotionFormat, g_state.fgMotionImage) &&
                       bind_motion_probe(resources.probe_buffer, resources.probe_mapped,
                                         resources.probe_bytes);
    if (!bound) {
        release_images();
        return kInvalidParameter;
    }
    g_state.imagesRenderWidth = g_state.renderWidth;
    g_state.imagesRenderHeight = g_state.renderHeight;
    g_state.imagesOutputWidth = g_state.outputWidth;
    g_state.imagesOutputHeight = g_state.outputHeight;
    return kSuccess;
}

void release_images() noexcept {
    if (g_state.motionImage.image != VK_NULL_HANDLE) {
        wait_device_idle();
    }
    g_state.motionImage = DlssBoundImage{};
    g_state.outputImage = DlssBoundImage{};
    g_state.rrOutputImage = DlssBoundImage{};
    g_state.fgDepthImage = DlssBoundImage{};
    g_state.fgHudlessImage = DlssBoundImage{};
    g_state.fgUiImage = DlssBoundImage{};
    g_state.fgMotionImage = DlssBoundImage{};
    release_motion_probe();
    invalidate_tone_map_bindings();
    invalidate_motion_bindings();
    g_state.imagesRenderWidth = 0;
    g_state.imagesRenderHeight = 0;
    g_state.imagesOutputWidth = 0;
    g_state.imagesOutputHeight = 0;
}

}
