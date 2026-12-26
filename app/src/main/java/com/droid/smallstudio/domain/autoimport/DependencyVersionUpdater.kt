package com.droid.smallstudio.domain.autoimport

/**
 * Met à jour la version d'une dépendance déjà déclarée, comme le fait la quick-fix
 * « Newer Library Versions Available » d'Android Studio.
 *
 * Gère : libs.versions.toml (`version.ref`, `version = "x"`, notation `"g:a:v"`, `module = "g:a:v"`)
 * et les notations directes `"g:a:v"` dans les scripts Gradle.
 * Retourne uniquement les fichiers modifiés.
 */
object DependencyVersionUpdater {

    private val SECTION_RE = Regex("""^\s*\[([A-Za-z0-9_.-]+)]\s*$""")

    fun applyUpdate(
        files: Map<String, String>,
        group: String,
        artifact: String,
        newVersion: String
    ): Map<String, String> {
        val changed = LinkedHashMap<String, String>()
        val coord = Regex.escape("$group:$artifact")
        var versionRefKey: String? = null
        var catalogPath: String? = null

        // 1. Catalogues TOML : section [libraries]
        for ((path, text) in files) {
            if (!path.endsWith(".toml")) continue
            val lines = text.split("\n").toMutableList()
            var section = ""
            var modified = false
            for (i in lines.indices) {
                val trimmed = lines[i].trim()
                SECTION_RE.matchEntire(trimmed)?.let { section = it.groupValues[1].lowercase() }
                if (section != "libraries") continue
                val line = lines[i]
                val matchesModule = Regex("""["']$coord(:[^"']*)?["']""").containsMatchIn(line)
                val matchesGroupName = Regex("""group\s*=\s*["']${Regex.escape(group)}["']""").containsMatchIn(line) &&
                    Regex("""name\s*=\s*["']${Regex.escape(artifact)}["']""").containsMatchIn(line)
                if (!matchesModule && !matchesGroupName) continue

                val ref = Regex("""version\.ref\s*=\s*["']([^"']+)["']""").find(line)
                if (ref != null) {
                    versionRefKey = ref.groupValues[1]
                    catalogPath = path
                    continue
                }
                val inline = Regex("""(\bversion\s*=\s*)["'][^"']*["']""")
                var updated = line
                if (inline.containsMatchIn(line)) {
                    updated = inline.replace(line) { "${it.groupValues[1]}\"$newVersion\"" }
                } else {
                    val full = Regex("""(["'])$coord:[^"']+\1""")
                    if (full.containsMatchIn(line)) {
                        updated = full.replace(line) { "\"$group:$artifact:$newVersion\"" }
                    }
                }
                if (updated != line) {
                    lines[i] = updated
                    modified = true
                }
            }
            if (modified) changed[path] = lines.joinToString("\n")
        }

        // 2. Version partagée via version.ref -> [versions]
        val refKey = versionRefKey
        val tomlPath = catalogPath
        if (refKey != null && tomlPath != null) {
            val base = changed[tomlPath] ?: files.getValue(tomlPath)
            val lines = base.split("\n").toMutableList()
            var section = ""
            var modified = false
            for (i in lines.indices) {
                SECTION_RE.matchEntire(lines[i].trim())?.let { section = it.groupValues[1].lowercase() }
                if (section != "versions") continue
                val re = Regex("""^(\s*${Regex.escape(refKey)}\s*=\s*)["'][^"']*["'](.*)$""")
                val m = re.matchEntire(lines[i]) ?: continue
                lines[i] = "${m.groupValues[1]}\"$newVersion\"${m.groupValues[2]}"
                modified = true
            }
            if (modified) changed[tomlPath] = lines.joinToString("\n")
        }

        // 3. Notations directes dans les scripts Gradle
        val direct = Regex("""(["'])$coord:[^"':]+\1""")
        for ((path, text) in files) {
            if (path.endsWith(".toml")) continue
            if (!direct.containsMatchIn(text)) continue
            val updated = direct.replace(text) { m ->
                "${m.groupValues[1]}$group:$artifact:$newVersion${m.groupValues[1]}"
            }
            if (updated != text) changed[path] = updated
        }
        return changed
    }
}
