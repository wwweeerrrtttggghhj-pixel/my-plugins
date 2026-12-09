version = "2.1.0"
description = "Smooth transitions when you switch servers and channels, with a choice of style and speed"

aliucord {
    changelog.set(
        """
        # 2.1.0
        * Animates sheets, dialogs, settings pages and optionally every other screen
        # 2.0.0
        * 12 animation styles, 4 easing types, profile sheet animation, per-place settings
        # 1.0.0
        * Initial release
        """.trimIndent(),
    )

    System.getenv("GITHUB_REPOSITORY")?.let { github("https://github.com/$it") }

    deploy.set(false)
}
