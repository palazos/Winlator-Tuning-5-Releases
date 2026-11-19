package com.winlator.cmod.modules

import org.json.JSONArray
import org.json.JSONObject

data class UiContribution(
    val slot: String,
    val id: String,
    val order: Int = 100,
    val label: String? = null,
    val menuId: Int = 0
)

data class ModuleManifest(
    val moduleId: String,
    val version: String,
    val minProductVersion: Int,
    val displayName: String,
    val description: String,
    val engineSlot: String?,
    val requires: List<String>,
    val conflicts: List<String>,
    val provides: List<String>,
    val uiContributions: List<UiContribution>,
    val dex: List<String>,
    val nativeLibs: List<String>
) {
    companion object {
        fun parse(json: JSONObject): ModuleManifest {
            fun strings(key: String): List<String> {
                val arr = json.optJSONArray(key) ?: return emptyList()
                return buildList {
                    for (i in 0 until arr.length()) add(arr.getString(i))
                }
            }
            val ui = json.optJSONArray("uiContributions") ?: JSONArray()
            val contributions = buildList {
                for (i in 0 until ui.length()) {
                    val o = ui.getJSONObject(i)
                    add(
                        UiContribution(
                            slot = o.getString("slot"),
                            id = o.getString("id"),
                            order = o.optInt("order", 100),
                            label = o.optString("label").ifBlank { null },
                            menuId = o.optInt("menuId", 0)
                        )
                    )
                }
            }
            return ModuleManifest(
                moduleId = json.getString("moduleId"),
                version = json.getString("version"),
                minProductVersion = json.optInt("minProductVersion", 0),
                displayName = json.getString("displayName"),
                description = json.optString("description"),
                engineSlot = json.optString("engineSlot").ifBlank { null },
                requires = strings("requires"),
                conflicts = strings("conflicts"),
                provides = strings("provides"),
                uiContributions = contributions,
                dex = strings("dex"),
                nativeLibs = strings("nativeLibs")
            )
        }
    }
}
