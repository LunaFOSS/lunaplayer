package com.lunaplayer.app.data

import com.google.re2j.Pattern
import java.util.Locale

/** Directory rules affect indexed device audio; explicit document imports retain their scope.
 * Filename exclusions apply to both sources. RE2 keeps user patterns linear in filename length. */
data class ScanRules(
    val includedFolders: List<String> = emptyList(),
    val excludedFolders: List<String> = emptyList(),
    val blockedNames: List<String> = emptyList(),
    val blockedPatterns: List<String> = emptyList(),
) {
    val hasFilters: Boolean get() = includedFolders.isNotEmpty() || excludedFolders.isNotEmpty() || blockedNames.isNotEmpty() || blockedPatterns.isNotEmpty()
    fun normalized() = copy(
        includedFolders = includedFolders.map(::normalizeFolder).filter(String::isNotBlank).distinct(),
        excludedFolders = excludedFolders.map(::normalizeFolder).filter(String::isNotBlank).distinct(),
        blockedNames = blockedNames.map(String::trim).filter(String::isNotBlank).distinct(),
        blockedPatterns = blockedPatterns.map(String::trim).filter(String::isNotBlank).distinct(),
    )

    fun validationError(): String? {
        for ((index, expression) in blockedPatterns.withIndex()) {
            if (expression.length > 512) return "Regex ${index + 1}: maximum 512 characters"
            try { Pattern.compile(expression, Pattern.CASE_INSENSITIVE) }
            catch (error: com.google.re2j.PatternSyntaxException) { return "Regex ${index + 1}: ${error.message}" }
        }
        return null
    }

    fun compile(): CompiledScanRules {
        require(validationError() == null) { validationError().orEmpty() }
        return CompiledScanRules(normalized())
    }
}

class CompiledScanRules internal constructor(val rules: ScanRules) {
    private val names = rules.blockedNames.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }
    private val patterns = rules.blockedPatterns.map { Pattern.compile(it, Pattern.CASE_INSENSITIVE) }

    fun acceptsName(fileName: String): Boolean = (names.isEmpty() || fileName.lowercase(Locale.ROOT) !in names) &&
        patterns.none { it.matcher(fileName).find() }

    fun acceptsFolder(folder: String, absoluteFolder: String = folder): Boolean {
        fun matches(rule: String): Boolean = withinFolder(if (rule.startsWith('/')) absoluteFolder else folder, rule)
        return (rules.includedFolders.isEmpty() || rules.includedFolders.any(::matches)) &&
            rules.excludedFolders.none(::matches)
    }

    fun accepts(track: Track): Boolean = acceptsName(track.fileName) &&
        (!track.id.startsWith("media:") || acceptsFolder(relativeFolder(track.folder), track.folder))

    /** Apply folder restrictions inside MediaStore, before loading track rows. */
    fun sqlSelection(relativePathsAvailable: Boolean): Pair<String?, Array<String>?> {
        val arguments = ArrayList<String>()
        fun condition(rule: String): String {
            val relative = !rule.startsWith('/') && relativePathsAvailable
            val column = if (relative) "relative_path" else "_data"
            val path = if (relative || rule.startsWith('/')) rule else "/storage/emulated/0/$rule"
            val escaped = path.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
            // _data includes the file; relative_path is a directory with a trailing slash.
            arguments += "$escaped/%"
            return "COALESCE($column, '') LIKE ? ESCAPE '\\'"
        }
        val parts = ArrayList<String>()
        if (rules.includedFolders.isNotEmpty()) parts += rules.includedFolders.joinToString(" OR ", "(", ")", transform = ::condition)
        if (rules.excludedFolders.isNotEmpty()) parts += rules.excludedFolders.joinToString(" OR ", "NOT (", ")", transform = ::condition)
        return if (parts.isEmpty()) null to null else parts.joinToString(" AND ") to arguments.toTypedArray()
    }
}

private val repeatedSlashes = Regex("/+")
private val primaryStorage = Regex("^/storage/emulated/[0-9]+/")
private val secondaryStorage = Regex("^/storage/[^/]+/")
internal fun normalizeFolder(value: String): String = value.trim().replace('\\', '/').replace(repeatedSlashes, "/").trimEnd('/')
internal fun withinFolder(folder: String, parent: String): Boolean {
    val actual = normalizeFolder(folder)
    val root = normalizeFolder(parent)
    return actual.equals(root, true) || actual.startsWith("$root/", true)
}
internal fun relativeFolder(folder: String): String = normalizeFolder(folder)
    .replace(primaryStorage, "")
    .replace(secondaryStorage, "")
