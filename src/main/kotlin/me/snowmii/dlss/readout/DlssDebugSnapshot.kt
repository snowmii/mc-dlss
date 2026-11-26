package me.snowmii.dlss.readout

import me.snowmii.dlss.render.RenderRuntime

object DlssDebugSnapshot {
	private val STATUS_PATTERN = Regex("status=0x([0-9a-fA-F]+)")

	@Volatile
	private var frameGeneration: List<String> = emptyList()

	fun record(message: String) {
		when {
			message.startsWith("Frame generation resumed") -> frameGeneration = listOf("FG resumed")
			message.startsWith("Frame generation suspended") -> {
				val status = STATUS_PATTERN.find(message)?.groupValues?.get(1)?.toIntOrNull(16)
				val line = status?.let { "FG suspended (${RenderRuntime.describeFgStatus(it)})" } ?: "FG suspended"
				frameGeneration = listOf(line)
			}
		}
	}

	fun lines(): List<String> = frameGeneration

	internal fun clear() {
		frameGeneration = emptyList()
	}
}
