package me.snowmii.dlss.client

import me.snowmii.dlss.readout.DlssDebugSnapshot
import me.snowmii.dlss.readout.SessionReadout
import me.snowmii.streamline.FgState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SessionReadoutTest {
	@Test
	fun `fg monitor suffix spells status and fence and vanishes without state`() {
		assertEquals(
			", fg=status=0 fence=3",
			SessionReadout.fgMonitorSuffix(FgState(0, 2, 3, 0L)),
		)
		assertEquals("", SessionReadout.fgMonitorSuffix(null))
	}

	@Test
	fun `fg fps line puts presented fps first with multiplier and hides at 1x`() {
		assertEquals(
			"468 fps (2x 234) T: inf (immediate) @280Hz",
			SessionReadout.formatFpsLine("234 fps T: inf (immediate) @280Hz", 234, FgState(0, 2, 3, 0L)),
		)
		assertEquals(
			"360 fps (3x 120) T: 120 (mailbox) @280Hz",
			SessionReadout.formatFpsLine("120 fps T: 120 (mailbox) @280Hz", 120, FgState(0, 3, 5, 0L)),
		)
		assertEquals(
			"234 fps T: inf (immediate) @280Hz",
			SessionReadout.formatFpsLine("234 fps T: inf (immediate) @280Hz", 234, FgState(0, 1, 3, 0L)),
		)
	}

	@Test
	fun `fg suspension readout and snapshot surface the suspension reason`() {
		assertEquals(
			"on (suspended) (status=0x2: reflex off)",
			SessionReadout.frameGenerationStatus(true, false, "status=0x2: reflex off"),
		)
		DlssDebugSnapshot.clear()
		DlssDebugSnapshot.record("Frame generation suspended: slDLSSGGetState status=0x2 (eDLSSGStatusOk=0)")
		assertEquals(listOf("FG suspended (status=0x2: reflex off)"), DlssDebugSnapshot.lines())
		DlssDebugSnapshot.record("Frame generation resumed: slDLSSGGetState status=0x0 (eDLSSGStatusOk).")
		assertEquals(listOf("FG resumed"), DlssDebugSnapshot.lines())
		DlssDebugSnapshot.clear()
	}
}
