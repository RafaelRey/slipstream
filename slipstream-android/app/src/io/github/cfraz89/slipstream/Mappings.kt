package io.github.cfraz89.slipstream

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Key codes as the core reports them. */
enum class Input(val code: Int, val title: String) {
    UP(19, "Up"),
    DOWN(20, "Down"),
    LEFT(21, "Left"),
    RIGHT(22, "Right"),
    SELECT(23, "Select"),
    BACK(4, "Back"),
    HOME(3, "Home"),
    VOICE(231, "Voice");

    companion object {
        fun of(code: Int) = entries.firstOrNull { it.code == code }
    }
}

enum class Action(val title: String) {
    NEXT("Next item"),
    PREVIOUS("Previous item"),
    UP("Up"),
    DOWN("Down"),
    LEFT("Left"),
    RIGHT("Right"),
    SELECT("Select"),
    BACK("Back"),
    HOME("Home"),
    VOICE("Voice assistant"),
    NONE("Nothing"),
}

/** Physical layout of a unit's inputs, for drawing a mapping. */
data class Pad(
    val up: Input,
    val down: Input,
    val left: Input,
    val right: Input,
    val centre: Input,
    val buttons: List<Input>,
) {
    companion object {
        val STANDARD = Pad(Input.UP, Input.DOWN, Input.LEFT, Input.RIGHT, Input.SELECT, listOf(Input.BACK, Input.HOME, Input.VOICE))
    }
}

/** See [Presses]. Media keys always pass through unmapped. */
data class Mapping(
    val id: String,
    val name: String,
    val actions: Map<Input, Action>,
    val builtIn: Boolean,
    val description: String = "",
    val doublePress: Map<Input, Action> = emptyMap(),
    val longPress: Map<Input, Action> = emptyMap(),
    val pad: Pad = Pad.STANDARD,
) {
    fun action(input: Input) = actions[input] ?: Action.NONE
}

/** As the unit identified itself. */
data class HeadUnit(
    val bluetoothName: String?,
    val name: String?,
    val model: String?,
    val manufacturer: String?,
    val vehicle: String? = null,
    val address: String? = null,
) {
    /** As the user named it, where they did. */
    fun title(context: Context): String? =
        address?.let { Devices.title(context, it, bluetoothName ?: it) } ?: bluetoothName
}

/** Built-in mappings per unit model, plus custom ones. Profiles default to their model's first. */
object Mappings {
    private const val TAG = "slipstream"
    private const val PREF_CUSTOM = "profiles_custom"
    private const val PREF_CHOSEN = "mapping"
    private const val PREF_UNIT = "unit"

    /** Each input as its nearest Android key. */
    val direct = Mapping(
        "direct", "Direct",
        mapOf(
            Input.UP to Action.UP, Input.DOWN to Action.DOWN,
            Input.LEFT to Action.LEFT, Input.RIGHT to Action.RIGHT,
            Input.SELECT to Action.SELECT, Input.BACK to Action.BACK,
            Input.HOME to Action.HOME, Input.VOICE to Action.VOICE,
        ),
        true, "Unmapped: each input as its nearest Android key",
    )

    private class BuiltIn(val mapping: Mapping, val matches: (HeadUnit) -> Boolean)

    /** The 1000MT-X dash. */
    private fun cfmoto(unit: HeadUnit) = unit.model.equals("FA85", ignoreCase = true)

    /** Its d-pad sends back for left, select for right and voice for the middle. */
    private val cfmotoPad = Pad(Input.UP, Input.DOWN, Input.BACK, Input.SELECT, Input.VOICE, emptyList())

    /** A unit's first match is its default. */
    private val builtIns = listOf(
        BuiltIn(
            Mapping(
                "cfmoto-1000mtx-dpad", "CFMoto 1000MT-X d-pad",
                mapOf(
                    Input.UP to Action.UP, Input.DOWN to Action.DOWN,
                    Input.BACK to Action.LEFT, Input.SELECT to Action.RIGHT,
                    Input.VOICE to Action.SELECT,
                ),
                true, "Arrows move; the middle button selects, hold for the assistant",
                longPress = mapOf(Input.VOICE to Action.VOICE),
                pad = cfmotoPad,
            ),
            ::cfmoto,
        ),
        BuiltIn(
            Mapping(
                "cfmoto-1000mtx-standard", "CFMoto 1000MT-X standard",
                mapOf(
                    Input.UP to Action.PREVIOUS, Input.DOWN to Action.NEXT,
                    Input.BACK to Action.BACK, Input.SELECT to Action.SELECT,
                    Input.VOICE to Action.VOICE,
                ),
                true, "Up and down step through items, left is back, right selects",
                pad = cfmotoPad,
            ),
            ::cfmoto,
        ),
    )

    /** Keyed by profile id. */
    @Volatile private var cached: Pair<String, Mapping>? = null

    fun identified(context: Context, unit: HeadUnit) {
        Log.i(TAG, "Head unit: $unit")
        Variant.prefs(context).edit().putString(
            PREF_UNIT,
            JSONObject().apply {
                put("bluetooth", unit.bluetoothName)
                put("name", unit.name)
                put("model", unit.model)
                put("manufacturer", unit.manufacturer)
                put("vehicle", unit.vehicle)
                put("address", unit.address)
            }.toString(),
        ).apply()
        cached = null
    }

    /** The last unit connected. */
    fun unit(context: Context): HeadUnit? {
        val json = Variant.prefs(context).getString(PREF_UNIT, null) ?: return null
        return try {
            val o = JSONObject(json)
            HeadUnit(
                o.optStringOrNull("bluetooth"), o.optStringOrNull("name"), o.optStringOrNull("model"),
                o.optStringOrNull("manufacturer"), o.optStringOrNull("vehicle"), o.optStringOrNull("address"),
            )
        } catch (e: Exception) {
            null
        }
    }

    /** Cheap: read for every key. */
    fun active(context: Context): Mapping {
        val profile = Profiles.currentId(context)
        cached?.let { (id, mapping) -> if (id == profile) return mapping }
        return resolve(context).also { cached = profile to it }
    }

    /** Built-ins for the last unit's model, default first. */
    fun forUnit(context: Context): List<Mapping> {
        val unit = unit(context) ?: return emptyList()
        return builtIns.filter { it.matches(unit) }.map { it.mapping }
    }

    fun automatic(context: Context): Mapping = forUnit(context).firstOrNull() ?: direct

    private fun resolve(context: Context): Mapping {
        val id = chosen(context) ?: return automatic(context)
        return all(context).firstOrNull { it.id == id } ?: automatic(context)
    }

    fun all(context: Context): List<Mapping> = listOf(direct) + builtIns.map { it.mapping } + custom(context)

    /** Null for automatic. */
    fun chosen(context: Context): String? = Variant.prefs(context).getString(PREF_CHOSEN, null)

    fun choose(context: Context, id: String?) {
        Variant.prefs(context).edit().apply { if (id == null) remove(PREF_CHOSEN) else putString(PREF_CHOSEN, id) }.apply()
        cached = null
    }

    /** After a profile switch. */
    fun invalidate() {
        cached = null
    }

    /** Shared by every profile. */
    fun custom(context: Context): List<Mapping> {
        val json = Profiles.global(context).getString(PREF_CUSTOM, null) ?: return emptyList()
        return try {
            val array = JSONArray(json)
            (0 until array.length()).map { i ->
                val o = array.getJSONObject(i)
                Mapping(
                    o.getString("id"), o.getString("name"), readActions(o.getJSONObject("actions")), false, "Custom",
                    doublePress = o.optJSONObject("double")?.let(::readActions).orEmpty(),
                    longPress = o.optJSONObject("long")?.let(::readActions).orEmpty(),
                    pad = o.optJSONArray("pad")?.let { runCatching { readPad(it) }.getOrNull() } ?: Pad.STANDARD,
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Custom mappings unreadable", e)
            emptyList()
        }
    }

    fun save(context: Context, mapping: Mapping) {
        writeCustom(context, custom(context).filter { it.id != mapping.id } + mapping.copy(builtIn = false))
    }

    fun delete(context: Context, id: String) {
        if (chosen(context) == id) choose(context, null)
        writeCustom(context, custom(context).filter { it.id != id })
    }

    fun copyOf(from: Mapping) =
        from.copy(id = UUID.randomUUID().toString(), name = "${from.name} (custom)", builtIn = false, description = "Custom")

    private fun writeCustom(context: Context, mappings: List<Mapping>) {
        val array = JSONArray()
        for (m in mappings) {
            array.put(
                JSONObject().apply {
                    put("id", m.id)
                    put("name", m.name)
                    put("actions", writeActions(m.actions))
                    put("double", writeActions(m.doublePress))
                    put("long", writeActions(m.longPress))
                    put("pad", writePad(m.pad))
                },
            )
        }
        Profiles.global(context).edit().putString(PREF_CUSTOM, array.toString()).apply()
        cached = null
    }

    private fun readActions(map: JSONObject): Map<Input, Action> = Input.entries.mapNotNull { input ->
        map.optStringOrNull(input.name)?.let { a -> runCatching { input to Action.valueOf(a) }.getOrNull() }
    }.toMap()

    /** Order: up, down, left, right, centre, buttons. */
    private fun writePad(pad: Pad) = JSONArray(
        (listOf(pad.up, pad.down, pad.left, pad.right, pad.centre) + pad.buttons).map { it.name },
    )

    private fun readPad(array: JSONArray): Pad? {
        val inputs = (0 until array.length()).map { Input.valueOf(array.getString(it)) }
        if (inputs.size < 5) return null
        return Pad(inputs[0], inputs[1], inputs[2], inputs[3], inputs[4], inputs.drop(5))
    }

    private fun writeActions(actions: Map<Input, Action>) =
        JSONObject().apply { actions.forEach { (input, action) -> put(input.name, action.name) } }

    private fun JSONObject.optStringOrNull(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }
}
