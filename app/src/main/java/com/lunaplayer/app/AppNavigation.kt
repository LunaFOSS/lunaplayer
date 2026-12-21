package com.lunaplayer.app

import androidx.compose.runtime.saveable.listSaver
import com.lunaplayer.app.data.navigationDestinations

internal data class AppPage(val route: String, val visit: Long = 0L) {
    val stateKey: String get() = if (visit == 0L) route else "visit:$visit"
}

internal data class PageOrigin(val page: AppPage, val reopenQueue: Boolean = false)

/**
 * Root pages reuse their browsing state when revisited. Contextual links have distinct saved
 * state so Back can restore an earlier visit to the same destination.
 *
 * The revision also changes on Back. Search uses it to start empty even when the saved page
 * and its scroll position are restored.
 */
internal data class AppNavigation(
    val page: AppPage,
    val history: List<PageOrigin> = emptyList(),
    val revision: Long = 0L,
) {
    val previous: PageOrigin? get() = history.lastOrNull()

    fun open(route: String, fromQueue: Boolean = false): AppNavigation {
        if (page.route == route && !fromQueue) return this
        val next = revision + 1
        return AppNavigation(
            AppPage(route, if ('/' in route || fromQueue) next else 0L),
            (history + PageOrigin(page, fromQueue)).takeLast(HISTORY_LIMIT),
            next,
        )
    }

    fun back(): AppNavigation = previous?.let { AppNavigation(it.page, history.dropLast(1), revision + 1) } ?: this

    fun startAt(route: String): AppNavigation =
        if (page == AppPage(route) && history.isEmpty()) this
        else AppNavigation(AppPage(route), revision = revision + 1)

    fun closeQueueReturns(): AppNavigation =
        copy(history = history.map { if (it.reopenQueue) it.copy(reopenQueue = false) else it })

    fun discardedPages(next: AppNavigation): List<AppPage> {
        val retained = (next.history.map { it.page } + next.page).toSet()
        return (history.map { it.page } + page).filter { it.visit != 0L && it !in retained }
    }

    companion object {
        private const val HISTORY_LIMIT = 32
        private val routes = navigationDestinations + listOf("Appearance", "Transfer", "Diagnostics")

        val Saver = listSaver<AppNavigation, Any>(
            save = { navigation ->
                buildList {
                    add(navigation.page.route)
                    add(navigation.page.visit)
                    add(navigation.revision)
                    navigation.history.forEach { origin ->
                        add(origin.page.route)
                        add(origin.page.visit)
                        add(origin.reopenQueue)
                    }
                }
            },
            restore = { saved ->
                // A saved task can outlive the screen it was showing when the app was updated.
                val history = (3 until saved.size step 3).mapNotNull { index ->
                    val route = saved[index] as String
                    if (route.substringBefore('/') in routes) {
                        PageOrigin(AppPage(route, saved[index + 1] as Long), saved[index + 2] as Boolean)
                    } else null
                }
                val route = saved[0] as String
                val restored = AppNavigation(AppPage(route, saved[1] as Long), history, saved[2] as Long)
                if (route.substringBefore('/') in routes) restored
                else if (history.isEmpty()) restored.startAt("Library") else restored.back()
            },
        )
    }
}
