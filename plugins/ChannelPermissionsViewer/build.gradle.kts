version = "2.0.1"
description = "Long-press a visible channel to see its roles, people with special access and who is inside a voice channel"

aliucord {
    changelog.set(
        """
        # 2.0.1
        * Fix menu entry not showing (now found through the menu's view binding)
        # 2.0.0
        * Visible channels only (hidden channel support removed)
        * Voice channels: live list of who is inside, with mute/deafen/camera/stream state
        * Clearer role groups: can enter, view only, denied
        # 1.0.1
        * Fix long-press on hidden channels being cleared by ShowHiddenChannels
        # 1.0.0
        * Initial release
        """.trimIndent(),
    )

    System.getenv("GITHUB_REPOSITORY")?.let { github("https://github.com/$it") }

    deploy.set(false)
}
