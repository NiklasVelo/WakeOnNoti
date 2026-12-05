package io.github.niklasvelo.wakeonnoti.data

/**
 * What the import dialog asks before a file replaces everything. No Android in here, so that tests
 * reach it.
 *
 * [fileIsNewer]: the chosen file is from a newer version ([Config.isNewer]), so only part of it
 * would be imported. [ownIsNewer]: the app's own config.json is, so the import writes over it
 * ([ConfigKeeper.fromNewer]).
 */
fun importQuestion(ownRules: Int, fileRules: Int, fileIsNewer: Boolean, ownIsNewer: Boolean): String {
    val parts = mutableListOf("This replaces your $ownRules rules and all settings with the $fileRules rules from the file.")
    if (fileIsNewer) {
        parts += "The file is from a newer WakeOnNoti: what this version does not know is left out, so rules " +
            "may behave differently. Update first to keep everything."
    }
    if (ownIsNewer) {
        parts += "Your current settings file is from a newer WakeOnNoti: importing writes over it. A copy stays " +
            "inside the app."
    }
    return parts.joinToString("\n\n")
}
