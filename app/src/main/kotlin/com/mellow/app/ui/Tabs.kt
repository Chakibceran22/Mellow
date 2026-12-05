package com.mellow.app.ui

import com.mellow.core.designsystem.component.TabItem
import com.mellow.core.designsystem.icon.MellowIcons

/** The pages of the app, in the order they sit side by side and in the bar at the bottom. */
internal enum class Tab(val label: String) {
    Home("Home"),
    Library("Library"),
    Search("Search"),
    Settings("Settings"),
}

internal val TabItems: List<TabItem> = listOf(
    TabItem(Tab.Home.label, MellowIcons.Home, MellowIcons.HomeSelected),
    TabItem(Tab.Library.label, MellowIcons.Library, MellowIcons.LibrarySelected),
    TabItem(Tab.Search.label, MellowIcons.Search, MellowIcons.SearchSelected),
    TabItem(Tab.Settings.label, MellowIcons.Settings, MellowIcons.SettingsSelected),
)
