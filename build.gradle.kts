plugins {
    id("com.android.application") version "9.4.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.10" apply false
}

defaultTasks(":app:assembleRelease")

val checkSourceHygiene = tasks.register("checkSourceHygiene") {
    group = "verification"
    description = "Checks that Kotlin and Java source files contain no raw NUL bytes."
    val sources = fileTree("app/src") { include("**/*.kt", "**/*.java") }
    inputs.files(sources).withPathSensitivity(PathSensitivity.RELATIVE)
    doLast {
        val invalid = sources.mapNotNull { file ->
            val bytes = file.readBytes()
            val offset = bytes.indexOf(0)
            if (offset < 0) return@mapNotNull null
            val line = 1 + (0 until offset).count { bytes[it] == '\n'.code.toByte() }
            "${file.relativeTo(rootDir)}:$line"
        }
        check(invalid.isEmpty()) { "Write NUL as \\u0000 in source files. Found in ${invalid.joinToString()}" }
    }
}

tasks.register("check") {
    group = "verification"
    description = "Runs source hygiene, app JVM tests, and release lint."
    dependsOn(checkSourceHygiene, ":app:testDebugUnitTest", ":app:lintRelease")
}
