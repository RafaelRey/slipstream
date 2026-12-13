package io.github.cfraz89.slipstream

import android.content.Context
import android.view.KeyEvent
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** The phone remote's Remote tile: d-pads and buttons placed on a grid. Per profile. */
data class RemoteLayout(val pieces: List<Piece>) {
    enum class Mode(val title: String) { DPAD("D-pad"), BUTTONS("Buttons") }
    enum class PadStyle(val title: String) { ROUND("Round"), CROSS("Cross") }
    enum class Shape(val title: String) { ROUNDED("Rounded"), CIRCLE("Circle") }
    enum class Colour(val title: String) {
        NEUTRAL("Grey"), ACCENT("Accent"), RED("Red"), ORANGE("Orange"), YELLOW("Yellow"),
        GREEN("Green"), BLUE("Blue"), PURPLE("Purple"),
    }
    enum class Direction(val title: String, val key: Int) {
        UP("Up", KeyEvent.KEYCODE_DPAD_UP),
        DOWN("Down", KeyEvent.KEYCODE_DPAD_DOWN),
        LEFT("Left", KeyEvent.KEYCODE_DPAD_LEFT),
        RIGHT("Right", KeyEvent.KEYCODE_DPAD_RIGHT),
        CENTER("Centre", KeyEvent.KEYCODE_DPAD_CENTER),
    }

    /** A controller button, 0 for button 1, and what it shows: [icon] from [RemoteIcons] over [label]. */
    data class Binding(val button: Int, val label: String = "", val icon: String = "") {
        val code get() = KeyEvent.KEYCODE_BUTTON_1 + button
        fun shown() = label.ifBlank { "${button + 1}" }
    }

    sealed interface Piece {
        val id: Long
        val column: Int
        val row: Int
        val width: Int
        val height: Int
        fun at(column: Int, row: Int): Piece
        /** Null where the piece can't take that size. */
        fun resized(column: Int, row: Int, width: Int, height: Int): Piece?
    }

    /** Square; [Mode.BUTTONS] presses [bindings] in place of d-pad keys. */
    data class Pad(
        override val id: Long,
        override val column: Int,
        override val row: Int,
        val size: Int = 2,
        val mode: Mode = Mode.DPAD,
        val style: PadStyle = PadStyle.ROUND,
        val bindings: Map<Direction, Binding> = Direction.entries.associateWith { Binding(it.ordinal) },
    ) : Piece {
        override val width get() = size
        override val height get() = size
        override fun at(column: Int, row: Int) = copy(column = column, row = row)
        override fun resized(column: Int, row: Int, width: Int, height: Int) =
            if (width == height && width in PAD_SIZES) copy(column = column, row = row, size = width) else null
        fun binding(direction: Direction) = bindings[direction] ?: Binding(direction.ordinal)
    }

    data class Button(
        override val id: Long,
        override val column: Int,
        override val row: Int,
        val binding: Binding,
        override val width: Int = 1,
        override val height: Int = 1,
        val colour: Colour = Colour.NEUTRAL,
        val shape: Shape = Shape.ROUNDED,
    ) : Piece {
        override fun at(column: Int, row: Int) = copy(column = column, row = row)
        override fun resized(column: Int, row: Int, width: Int, height: Int) =
            if (width in BUTTON_SIZES && height in BUTTON_SIZES) copy(column = column, row = row, width = width, height = height) else null
    }

    val rows get() = pieces.maxOfOrNull { it.row + it.height } ?: 0

    /** Whether any piece presses controller buttons, so the controller is wanted. */
    val usesButtons get() = pieces.any { it is Button || (it is Pad && it.mode == Mode.BUTTONS) }

    /** On the grid and clear of the others. */
    fun fits(piece: Piece): Boolean {
        if (piece.column < 0 || piece.row < 0 || piece.column + piece.width > COLUMNS || piece.row + piece.height > MAX_ROWS) {
            return false
        }
        return pieces.none { other ->
            other.id != piece.id &&
                piece.column < other.column + other.width && other.column < piece.column + piece.width &&
                piece.row < other.row + other.height && other.row < piece.row + piece.height
        }
    }

    /** [piece] at the first free place in reading order, or null where there's none. */
    fun placed(piece: Piece): Piece? {
        for (r in 0 until MAX_ROWS) for (c in 0 until COLUMNS) {
            val moved = piece.at(c, r)
            if (fits(moved)) return moved
        }
        return null
    }

    fun with(piece: Piece) = RemoteLayout(pieces.filter { it.id != piece.id } + piece)

    fun without(id: Long) = RemoteLayout(pieces.filter { it.id != id })

    /** Controller buttons pressed by pieces other than [except]. */
    fun used(except: Long? = null): Set<Int> = pieces.filter { it.id != except }.flatMap { p ->
        when (p) {
            is Button -> listOf(p.binding.button)
            is Pad -> if (p.mode == Mode.BUTTONS) Direction.entries.map { p.binding(it).button } else emptyList()
        }
    }.toSet()

    /** The lowest controller button no piece uses yet, or null where all are taken. */
    fun freeButton(): Int? = used().let { used -> (0 until BUTTONS).firstOrNull { it !in used } }

    /** [pad] in Buttons mode, any binding clashing with another piece or direction moved to a free button; null if too few are free. */
    fun buttonMode(pad: Pad): Pad? {
        val taken = used(pad.id).toMutableSet()
        val bindings = HashMap<Direction, Binding>()
        for (d in Direction.entries) {
            var binding = pad.binding(d)
            if (binding.button in taken) {
                binding = binding.copy(button = (0 until BUTTONS).firstOrNull { it !in taken } ?: return null)
            }
            taken += binding.button
            bindings[d] = binding
        }
        return pad.copy(mode = Mode.BUTTONS, bindings = bindings)
    }

    companion object {
        const val COLUMNS = 4
        const val MAX_ROWS = 8
        const val BUTTONS = UhidGamepad.BUTTONS
        val PAD_SIZES = 2..COLUMNS
        val BUTTON_SIZES = 1..COLUMNS
        private const val PREF = "remote_layout"
        private const val LEGACY_BUTTONS = "remote_buttons"

        fun newId() = System.nanoTime()

        fun load(context: Context): RemoteLayout {
            val prefs = Variant.prefs(context)
            val saved = prefs.getString(PREF, null) ?: return legacy(context)
            return try {
                val list = JSONObject(saved).getJSONArray("pieces")
                RemoteLayout((0 until list.length()).mapNotNull { piece(list.getJSONObject(it)) })
            } catch (e: JSONException) {
                RemoteLayout(emptyList())
            }
        }

        fun save(context: Context, layout: RemoteLayout) {
            val json = JSONObject().put("pieces", JSONArray(layout.pieces.map(::json)))
            Variant.prefs(context).edit().putString(PREF, json.toString()).apply()
        }

        /** A d-pad over the old labelled button grid. */
        private fun legacy(context: Context): RemoteLayout {
            var layout = RemoteLayout(listOf(Pad(newId(), 1, 0)))
            val old = Variant.prefs(context).getString(LEGACY_BUTTONS, null) ?: return layout
            try {
                val json = JSONObject(old)
                val columns = json.optInt("columns", 3).coerceIn(1, COLUMNS)
                val rows = json.optInt("rows", 2).coerceIn(1, MAX_ROWS - 2)
                val labels = json.optJSONArray("labels") ?: JSONArray()
                for (index in 0 until columns * rows) {
                    val button = Button(newId() + index, index % columns, 2 + index / columns, Binding(index, labels.optString(index)))
                    if (layout.fits(button)) layout = layout.with(button)
                }
            } catch (e: JSONException) {
                // Just the d-pad.
            }
            return layout
        }

        private fun binding(json: JSONObject?) = Binding(
            json?.optInt("button", 0)?.coerceIn(0, BUTTONS - 1) ?: 0,
            json?.optString("label", "") ?: "",
            json?.optString("icon", "") ?: "",
        )

        private fun piece(json: JSONObject): Piece? {
            val id = json.optLong("id", newId())
            val column = json.optInt("column")
            val row = json.optInt("row")
            return when (json.optString("type")) {
                "pad" -> {
                    val bindings = json.optJSONObject("bindings")
                    Pad(
                        id, column, row,
                        json.optInt("size", 2).coerceIn(PAD_SIZES.first, PAD_SIZES.last),
                        enumOr(json.optString("mode"), Mode.DPAD),
                        enumOr(json.optString("style"), PadStyle.ROUND),
                        Direction.entries.associateWith { d ->
                            bindings?.optJSONObject(d.name)?.let(::binding) ?: Binding(d.ordinal)
                        },
                    )
                }
                "button" -> Button(
                    id, column, row, binding(json.optJSONObject("binding")),
                    json.optInt("width", 1).coerceIn(BUTTON_SIZES.first, BUTTON_SIZES.last),
                    json.optInt("height", 1).coerceIn(BUTTON_SIZES.first, BUTTON_SIZES.last),
                    enumOr(json.optString("colour"), Colour.NEUTRAL),
                    enumOr(json.optString("shape"), Shape.ROUNDED),
                )
                else -> null
            }
        }

        private fun json(binding: Binding) =
            JSONObject().put("button", binding.button).put("label", binding.label).put("icon", binding.icon)

        private fun json(piece: Piece): JSONObject {
            val json = JSONObject().put("id", piece.id).put("column", piece.column).put("row", piece.row)
            when (piece) {
                is Pad -> json.put("type", "pad").put("size", piece.size).put("mode", piece.mode.name)
                    .put("style", piece.style.name)
                    .put("bindings", JSONObject().apply { piece.bindings.forEach { (d, b) -> put(d.name, json(b)) } })
                is Button -> json.put("type", "button").put("binding", json(piece.binding))
                    .put("width", piece.width).put("height", piece.height)
                    .put("colour", piece.colour.name).put("shape", piece.shape.name)
            }
            return json
        }

        private inline fun <reified E : Enum<E>> enumOr(name: String, default: E) =
            enumValues<E>().firstOrNull { it.name == name } ?: default
    }
}
