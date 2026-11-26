#ifndef MC_DLSS_INTERNAL_IMAGES_H
#define MC_DLSS_INTERNAL_IMAGES_H

#include "internal/state.h"

namespace mc_dlss {

int32_t bind_images(const McDlssEvaluationResources& resources) noexcept;

void release_images() noexcept;

}

#endif
