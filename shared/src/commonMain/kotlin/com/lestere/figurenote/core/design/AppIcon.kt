package com.lestere.figurenote.core.design

import androidx.compose.ui.graphics.vector.ImageVector
import compose.icons.TablerIcons
import compose.icons.tablericons.Activity
import compose.icons.tablericons.Code
import compose.icons.tablericons.Eye
import compose.icons.tablericons.Home
import compose.icons.tablericons.Notes
import compose.icons.tablericons.Plus
import compose.icons.tablericons.Search
import compose.icons.tablericons.User

enum class AppIcon {
    Notes,
    Explore,
    Activity,
    Profile,
    Add,
    Source,
    Preview,
    Search,
}

fun AppIcon.vector(): ImageVector = when (this) {
    AppIcon.Notes -> TablerIcons.Notes
    AppIcon.Explore -> TablerIcons.Home
    AppIcon.Activity -> TablerIcons.Activity
    AppIcon.Profile -> TablerIcons.User
    AppIcon.Add -> TablerIcons.Plus
    AppIcon.Source -> TablerIcons.Code
    AppIcon.Preview -> TablerIcons.Eye
    AppIcon.Search -> TablerIcons.Search
}
