package com.carlink.core.settings

/** What a short press of a Reglink head unit's Mode button does (Settings › General). */
enum class ModeButtonAction {
    /** CarLink's own cycle: projection → CarLink Home → the last other app → projection. */
    SOURCE_CYCLE,

    /** Open AppSwitcher and leave the Mode key to it (the key is not consumed). */
    APP_SWITCHER,
}

/** AppSwitcher, TorstenH's SWC app launcher: https://play.google.com/store/apps/details?id=com.thf.AppSwitcher */
const val APP_SWITCHER_PACKAGE = "com.thf.AppSwitcher"
