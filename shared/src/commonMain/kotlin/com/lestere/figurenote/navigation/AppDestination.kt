package com.lestere.figurenote.navigation

import com.lestere.figurenote.core.design.AppIcon

enum class AppDestination(
    val label: String,
    val icon: AppIcon,
) {
    Notes("Notes", AppIcon.Notes),
    Explore("Explore", AppIcon.Explore),
    Activity("Activity", AppIcon.Activity),
    Profile("Profile", AppIcon.Profile),
}
