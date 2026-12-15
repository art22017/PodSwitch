package com.podswitch.platform

import android.content.Context
import android.content.SharedPreferences
import com.podswitch.core.*

class AndroidSettingsStore(context: Context) : SettingsStore {
    val prefs: SharedPreferences = context.getSharedPreferences("airpods", Context.MODE_PRIVATE)

    override fun currentConfig() = Config(
        enabled = prefs.getBoolean("enabled", false),
        mode = if (prefs.getBoolean("ask", false)) Mode.ASK else Mode.STEAL,
        enabledCategories = Category.entries.filterTo(mutableSetOf()) {
            prefs.getBoolean(it.name, it != Category.NOTIFICATION)
        },
        targetDeviceId = prefs.getString("target", null),
    )

    fun setEnabled(value: Boolean) = prefs.edit().putBoolean("enabled", value).apply()
    fun setMode(value: Mode) = prefs.edit().putBoolean("ask", value == Mode.ASK).apply()
    fun setCategoryEnabled(category: Category, value: Boolean) =
        prefs.edit().putBoolean(category.name, value).apply()

    fun select(address: String) = prefs.edit().putString("target", address).apply()
}
