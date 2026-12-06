version = "1.0.0"
description = "Shows each member's voice channel under their name in the member list"

aliucord {
    changelog.set(
        """
        # 1.0.0
        * Initial release
        """.trimIndent(),
    )

    // Uses your own repository automatically when built by GitHub Actions
    System.getenv("GITHUB_REPOSITORY")?.let { github("https://github.com/$it") }

    deploy.set(false)
}
