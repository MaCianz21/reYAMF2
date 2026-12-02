package com.mja.reyamf.common.model

data class Config(
    var reduceDPI: Int = 50,
    /*
     * VIRTUAL_DISPLAY_FLAG_SECURE                          1 << 2
     * VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY                1 << 3
     * VIRTUAL_DISPLAY_FLAG_ROTATES_WITH_CONTENT            1 << 7
     * VIRTUAL_DISPLAY_FLAG_TRUSTED                         1 << 10
     */
    var flags: Int = 1164,
    var coloredController: Boolean = false,
    /*
     * 0: move task only
     * 1: start activity only
     * 2: move task, failback to start activity
    */
    var windowfy: Int = 0,
    /*
     * 0: TextureView
     * 1: SurfaceView
    */
    var surfaceView: Int = 1,
    var recentBackHome: Boolean = false,
    var showImeInWindow: Boolean = false,
    var defaultWindowWidth: Int = 280,
    var defaultWindowHeight: Int = 380,
    var hookLauncher: HookLauncher = HookLauncher(),
    var showForceShowIME: Boolean = false,
    var portraitY: Int = 0,
    var landscapeY: Int = 0,
    var favApps: MutableList<FavApps> = mutableListOf(),
    var launchSideBarAtBoot: Boolean = false,
    var enableSidebar: Boolean = true,
    var sidebarTransparency: Int = 80,
    var windowRoundedCorner: Int = 20,
    /**
     * Thickness of the window's outline, in dp; 0 draws no outline. The outline is also the
     * window's resize grip, so this is how far in from the edge a drag starts a resize.
     */
    var windowBorderWidth: Int = 6,
    /** When true, the window glides out of the keyboard's way instead of jumping. */
    var animateImeWindowMove: Boolean = true,
    var sidebarPosition: Boolean = false,
    /**
     * When true, intents targeting an app that is already open in a reYAMF freeform window
     * will be redirected to that window instead of launching on the main display.
     */
    var redirectIntentToFreeform: Boolean = true
) {
    data class HookLauncher(
        var hookRecents: Boolean = true,
        var hookTaskbar: Boolean = true,
        var hookPopup: Boolean = true,
        var hookTransientTaskbar: Boolean = false,
    )
}