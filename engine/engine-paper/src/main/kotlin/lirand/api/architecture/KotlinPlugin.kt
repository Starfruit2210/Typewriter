package lirand.api.architecture

import org.bukkit.plugin.java.JavaPlugin
import lirand.api.LirandAPI

abstract class KotlinPlugin : JavaPlugin() {
	override fun onEnable() {
		try {
			LirandAPI.register(this)
		} catch (_: IllegalStateException) {}

		super.onEnable()
	}

}