package io.github.univers629.millet.ui.navigation

import kotlinx.serialization.Serializable
import top.yukonga.miuix.kmp.nav.core.NavKey

/**
 * Every route of the root navigation stack.
 *
 * The stack is persisted as JSON, so every route must be a `@Serializable`
 * polymorphic subclass and must only carry stable identity data.
 */
@Serializable
sealed interface Route : NavKey {
    @Serializable
    data object Main : Route

    // Only identity is stored here: the policy booleans of the model change with
    // the configuration, which would make equality unstable and the stack
    // impossible to rebuild after process death.
    @Serializable
    data class AppProfile(val packageName: String, val uid: Int) : Route

    @Serializable
    data object PolicyTemplates : Route

    @Serializable
    data class PolicyTemplateDetail(val templateId: String) : Route

    @Serializable
    data object CloudWhitelist : Route

    @Serializable
    data object Apps : Route

    @Serializable
    data object Appearance : Route

    @Serializable
    data object Oobe : Route

    @Serializable
    data object About : Route

    @Serializable
    data object AboutKnowledge : Route

    @Serializable
    data object AboutRepo : Route

    @Serializable
    data object AboutLicenses : Route
}

/** Settings sub-pages use the detail pane stack on wide screens and the main stack on narrow ones. */
val settingsPaneRoutes: Set<Route> = setOf(
    Route.Appearance,
    Route.Oobe,
    Route.About,
    Route.AboutKnowledge,
    Route.AboutRepo,
    Route.AboutLicenses,
)