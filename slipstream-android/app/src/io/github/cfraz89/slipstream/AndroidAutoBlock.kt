package io.github.cfraz89.slipstream

/** How the shell can keep Android Auto off a device. */
enum class AndroidAutoBlock {
    /** Without Bluetooth, it still works over USB. */
    BLUETOOTH,

    /** Disabled as an app, USB included. */
    DISABLE,

    /** Android lets the shell do neither, as with ColorOS's permission monitoring. */
    REFUSED,
    ;

    companion object {
        fun of(maySetOps: Boolean, mayDisable: Boolean) = when {
            maySetOps -> BLUETOOTH
            mayDisable -> DISABLE
            else -> REFUSED
        }

        fun named(name: String?) = entries.firstOrNull { it.name == name }
    }
}
