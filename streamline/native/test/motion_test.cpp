#include "internal/motion.h"

#include "doctest.h"

#include <cstdint>

using namespace mc_dlss;

TEST_CASE("motion_workgroup_count keeps whole workgroups on exact multiples") {
	CHECK(motion_workgroup_count(0) == 0);
	CHECK(motion_workgroup_count(kMotionWorkgroupSize) == 1);
	CHECK(motion_workgroup_count(2 * kMotionWorkgroupSize) == 2);
	CHECK(motion_workgroup_count(8 * kMotionWorkgroupSize) == 8);
}

TEST_CASE("motion_workgroup_count rounds partial workgroups up") {
	CHECK(motion_workgroup_count(1) == 1);
	CHECK(motion_workgroup_count(kMotionWorkgroupSize - 1) == 1);
	CHECK(motion_workgroup_count(kMotionWorkgroupSize + 1) == 2);
	CHECK(motion_workgroup_count(2 * kMotionWorkgroupSize - 1) == 2);
	CHECK(motion_workgroup_count(2 * kMotionWorkgroupSize + 1) == 3);
}
