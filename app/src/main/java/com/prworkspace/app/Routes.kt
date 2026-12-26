package com.prworkspace.app

import kotlinx.serialization.Serializable

@Serializable
data object HomeRoute

@Serializable
data class WorkspaceRoute(val workspaceId: String)

@Serializable
data class PrDetailRoute(val workspaceId: String, val repositoryFullName: String, val prNumber: Long)

@Serializable
data class CreatePrRoute(val workspaceId: String)

@Serializable
data object AddWorkspaceRoute

@Serializable
data object SettingsRoute
