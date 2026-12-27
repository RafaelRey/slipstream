package io.github.cfraz89.slipstream

/** Manual instructions for each setup issue. */
object SetupHelp {
    private const val WHY = "Slipstream uses wireless debugging to elevate its own privileges, allowing it to " +
        "perform actions that would normally be restricted by Android. This is necessary for CarPlay support " +
        "as well as for the Slipstream projection mode, extending the phone to the device, being able to" +
        "run external apps, and work with the screen off, without Android Auto."

    val developerOptions = Help(
        "Turn on Developer options",
        "$WHY Wireless debugging lives in Developer options.",
        listOf(
            "Tap Open to open About phone.",
            "Tap Build number seven times, and enter your PIN if asked.",
        ),
    )

    val wirelessDebugging = Help(
        "Turn on wireless debugging",
        "$WHY It needs Wi-Fi, just to start; after the first time, Slipstream turns it on itself.",
        listOf(
            "Connect the phone to Wi-Fi.",
            "Tap Open to open Developer options. If there's no Developer options, open About phone " +
                "and tap Build number seven times first.",
            "Turn on Wireless debugging, and allow it on this network.",
        ),
    )

    val pair = Help(
        "Pair with wireless debugging",
        "$WHY Pairing lets it in, once.",
        listOf(
            "Tap Pair. With Slipstream's accessibility service on, it opens the pairing dialog and " +
                "reads the code itself.",
            "Otherwise tap Pair Manually. In wireless debugging, tap \"Pair device with pairing code\", then " +
                "pull down Slipstream's notification, tap Enter code, and type the code.",
        ),
    )

    fun serverStopped(error: String?) = Help(
        "Start Slipstream's service",
        "Slipstream starts it through wireless debugging after each restart, which needs Wi-Fi." +
            (error?.let { " Last try: $it." } ?: ""),
        listOf(
            "Connect the phone to Wi-Fi.",
            "Tap Start.",
        ),
    )

    val installAndroidAuto = Help(
        "Install Android Auto",
        "Outside Slipstream mode, the device gets Android Auto, which comes from Google's Android Auto app.",
        listOf(
            "Tap Install to open Android Auto in the Play Store, and install it.",
            "Open it once and accept what it asks.",
        ),
    )

    val headUnitServer = Help(
        "Start Android Auto's head unit server",
        "Outside Slipstream mode, Slipstream gets Android Auto through the head unit server it runs on the " +
            "phone, and found it wasn't running when the device last connected. Android Auto only " +
            "runs it when asked, and stops it when the phone restarts or Android Auto updates.",
        listOf(
            "Tap Open to open Android Auto's settings.",
            "The first time only: scroll to the bottom, tap Version ten times, and confirm, to turn " +
                "on developer settings.",
            "Tap ⋮ at the top right, then Start head unit server. If it's running already, stop it " +
                "and start it again.",
            "Leave its notification be. The warning goes once the device next connects.",
        ),
    )

    val permissions = Help(
        "Permissions",
        "Bluetooth and nearby devices to find and talk to the device, and to join its Wi-Fi; " +
            "notifications for Slipstream's status; photos for the launcher's wallpaper.",
        listOf(
            "Tap Allow, and allow each one Android asks about.",
            "If one was refused before, allow it in Settings → Apps → Slipstream → Permissions.",
        ),
    )

    val usbDebugging = Help(
        "Turn on USB debugging",
        "Slipstream's service runs through adb, which stops along with it when wireless debugging " +
            "goes off with Wi-Fi, unless USB debugging is on. With it, the service stays up on the road " +
            "and restarts without Wi-Fi.",
        listOf("Tap Turn on.", "Or in Developer options, turn on USB debugging."),
    )

    val inputBlocked = Help(
        "Turn on USB debugging (Security settings)",
        "Xiaomi's HyperOS and MIUI block Slipstream from passing touches and switchgear presses to the " +
            "device until this is on. Slipstream still connects without it, and Android Auto mode doesn't need it.",
        listOf(
            "Tap Open to open Developer options.",
            "Turn on USB debugging (Security settings). It may ask you to sign in to a Mi account.",
            "If this warning stays, restart the phone.",
        ),
    )

    val blockRefused = Help(
        "Let Slipstream block Android Auto",
        "This phone stops Slipstream from blocking wireless Android Auto, which can take the device before " +
            "CarPlay connects. Slipstream still connects where it doesn't.",
        listOf(
            "Tap Open to open Developer options.",
            "On realme, OPPO and OnePlus, turn on Disable permission monitoring.",
            "On Xiaomi, turn on USB debugging (Security settings).",
            "If this warning stays, restart the phone.",
            "To do without, turn off Block wireless Android Auto in Settings, under General.",
        ),
    )

    val bluetooth = Help(
        "Bluetooth",
        "The device finds the phone, and starts each session, over Bluetooth.",
        listOf("Tap Turn on, or turn Bluetooth on from Quick Settings."),
    )

    val tailscale = Help(
        "Tailscale",
        "With Tailscale on, Slipstream's traffic goes through it and can't reach the device's Wi-Fi, " +
            "so the picture never starts. Excluding Slipstream keeps Tailscale for everything else.",
        listOf(
            "Tap Tailscale, then open its settings.",
            "Open \"App-based split tunneling\".",
            "Exclude Slipstream.",
            "Turn Tailscale off and on again if this step stays.",
        ),
    )

    val vpn = Help(
        "VPN",
        "With a VPN on, Slipstream's traffic goes through it and can't reach the device's Wi-Fi, " +
            "so the picture never starts.",
        listOf(
            "Open your VPN app's settings.",
            "Look for split tunneling, or excluded apps, and exclude Slipstream.",
            "If it has no such setting, turn the VPN off while riding.",
        ),
    )
}
