version = "1.3.0"
description = "Shows each member's voice channel under their name in the member list"

aliucord {
    changelog.set(
        """
        # 1.3.0
        * Join button tries to join the voice channel
        # 1.2.1
        * Join button always enabled
        # 1.2.0
        * Join button in the profile card
        # 1.1.0
        * Voice channel card in the member profile sheet
        # 1.0.0
        * Initial release
        """.trimIndent(),
    )

    // Uses your own repository automatically when built by GitHub Actions
    System.getenv("GITHUB_REPOSITORY")?.let { github("https://github.com/$it") }

    deploy.set(false)
}
