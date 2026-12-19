package com.example.netscanner

/** Τι είδους συσκευή είναι, με ένα emoji για εικονίδιο. */
enum class DeviceKind(val emoji: String, val label: String) {
    ROUTER("📶", "Router"),
    THIS("⭐", "Αυτό το κινητό"),
    PHONE("📱", "Κινητό / tablet"),
    TV("📺", "Τηλεόραση"),
    SPEAKER("🔊", "Ηχείο"),
    PRINTER("🖨️", "Εκτυπωτής"),
    CAMERA("📷", "Κάμερα"),
    SMART_HOME("🏠", "Έξυπνο σπίτι"),
    COMPUTER("💻", "Υπολογιστής"),
    STORAGE("🗄️", "Αποθήκευση / NAS"),
    CONSOLE("🎮", "Κονσόλα"),
    APPLE("🍏", "Συσκευή Apple"),
    UNKNOWN("🔹", "Συσκευή");

    companion object {
        fun fromName(name: String?): DeviceKind? = entries.firstOrNull { it.name == name }
    }
}

private val NAME_RULES: List<Pair<Regex, DeviceKind>> = listOf(
    Regex("iphone|ipad|android|galaxy|pixel|redmi|xiaomi|oneplus|huawei|oppo|realme|motorola|sm-[a-z]") to DeviceKind.PHONE,
    Regex("\\btv\\b|television|bravia|roku|chromecast|firetv|fire-tv|webos|tizen|shield") to DeviceKind.TV,
    Regex("printer|epson|canon|brother|laserjet|officejet|deskjet|\\bhp[-_ ]") to DeviceKind.PRINTER,
    Regex("\\bcam|camera|ipcam|hikvision|dahua|reolink|ezviz|tapo-c") to DeviceKind.CAMERA,
    Regex("sonos|echo|alexa|homepod|nest-?(mini|audio)|speaker|soundbar|bose|jbl") to DeviceKind.SPEAKER,
    Regex("playstation|\\bps[45]\\b|xbox|nintendo|switch") to DeviceKind.CONSOLE,
    Regex("synology|diskstation|qnap|\\bnas\\b") to DeviceKind.STORAGE,
    Regex("shelly|tasmota|esp[-_]?(8266|32)?|tuya|philips-hue|hue-bridge|smartthings|plug|bulb|tapo|sonoff") to DeviceKind.SMART_HOME,
    Regex("macbook|imac|mac-?mini|desktop|laptop|\\bpc\\b|windows|thinkpad|ubuntu|raspberry") to DeviceKind.COMPUTER,
    Regex("\\bapple\\b") to DeviceKind.APPLE,
)

/** Μαντεύει το είδος της συσκευής από τις υπηρεσίες mDNS και το όνομά της. */
fun classify(ip: String, host: Host?, saved: SavedDevice?, net: NetInfo?, vendor: String? = null): DeviceKind {
    if (net != null && ip == net.gateway) return DeviceKind.ROUTER
    if (net != null && ip == net.ip) return DeviceKind.THIS

    val services = host?.services.orEmpty()
    when {
        services.any { it == "Chromecast" || it == "Android TV" || it == "Fire TV" } -> return DeviceKind.TV
        services.any { it == "Εκτυπωτής" } -> return DeviceKind.PRINTER
        services.any { it == "HomeKit" } -> return DeviceKind.SMART_HOME
    }

    val name = listOfNotNull(saved?.customName, host?.mdnsName, host?.netbiosName, host?.dnsName, saved?.lastName, vendor)
        .joinToString(" ").lowercase()
    NAME_RULES.firstOrNull { (re, _) -> re.containsMatchIn(name) }?.let { return it.second }

    return when {
        services.any { it == "Spotify Connect" || it == "AirPlay ήχος" } &&
            services.none { it == "Υπολογιστής" } -> DeviceKind.SPEAKER
        services.any { it == "Υπολογιστής" || it == "SSH" } -> DeviceKind.COMPUTER
        services.any { it == "Κοινόχρηστος φάκελος" } -> DeviceKind.STORAGE
        services.any { it == "Apple συσκευή" || it == "AirPlay" } -> DeviceKind.APPLE
        host?.netbiosName != null -> DeviceKind.COMPUTER                 // απάντησε σε NetBIOS → Windows/Samba
        else -> DeviceKind.fromName(saved?.kind) ?: DeviceKind.UNKNOWN
    }
}
