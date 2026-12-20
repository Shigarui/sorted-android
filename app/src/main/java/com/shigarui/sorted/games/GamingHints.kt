package com.shigarui.sorted.games

/** Local discovery hints only. Never use these to select an APK or trust a publisher. */
internal object GamingHints {
    private val separators = Regex("[^a-z0-9]+")
    private val rules = listOf(
        "Emulation" to "retroarch|libretro|azahar(plus)?|citraplus|ppsspp|dolphin emulator|flycast|duckstation|melonds|skyemu|mupen64plus|snes9x|mgba|rpcs3|aethersx2|nethersx2|yuzu|ryujinx|cemu|xemu|game emulation|console emulator|(?:ps[1-4p]|playstation|nintendo|switch|gamecube|wii|xbox|3ds|snes|gba|dreamcast|sega) [a-z0-9 ]{0,20}emulat(?:or|ion)",
        "Ports & recompilations" to "[a-z0-9]*recomp(?:iled|ilation|android)?|decompilation|source port|native port|android port|port to android|openmw|zelda3|game port|game remake",
        "Handheld tools" to "odintools|ayn odin|retroid|anbernic|ayaneo|rg dds|pocket ds|gaming handheld|handheld gaming|gpd win|miyoo|powkiddy",
        "Controllers" to "gamepads?|game controllers?|joysticks?|controller friendly|controller mapping|keymapper|key mapping|xinput|dualshock|dualsense",
        "Frontends" to "emulationstation|es de|daijisho|pegasus frontend|retro gaming frontend|emulation frontend|game launcher|duetlauncher|recomplauncher",
        "ROMs & saves" to "roms|rom (?:manager|management|collection|sets?|hacks?|patcher|organizer)|savestates?|save (?:games?|files?|sync)|game saves?|chdman|chd|rvz|retroachievements|romvault|romm|3ds decryptor",
        "PC games on Android" to "winlator|gamehub|gamefusion|box64|box86|mobox|termux box|winnative|wine for android",
        "GPU drivers" to "turnip (?:vulkan |gpu |graphics )?drivers?|turnip vulkan|mesa turnip|adreno (?:vulkan |gpu |graphics )?drivers?|adreno ?tools|freedreno|mali gpu|vulkan drivers?|mesa drivers?"
    ).map { (label, terms) -> label to Regex(" (?:$terms) ") }

    fun labels(id: String, description: String, topics: String): Set<String> {
        val text = " " + (id.substringAfter('/') + " " + description + " " + topics)
            .lowercase().replace(separators, " ") + " "
        return rules.filter { it.second.containsMatchIn(text) }.mapTo(linkedSetOf()) { it.first }
    }
}
