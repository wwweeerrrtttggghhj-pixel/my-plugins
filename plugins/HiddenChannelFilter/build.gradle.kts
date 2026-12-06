version = "1.0.0"
description = "Hides channels revealed by ShowHiddenChannels except the ones you choose to keep"

aliucord {
    changelog.set(
        """
        # 1.0.0
        * Initial release
        """.trimIndent(),
    )

    System.getenv("GITHUB_REPOSITORY")?.let { github("https://github.com/$it") }

    deploy.set(false)
}
