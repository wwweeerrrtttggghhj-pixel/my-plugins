version = "1.1.0"
description = "Hides all channels, visible or hidden, except the ones you choose to keep"

aliucord {
    changelog.set(
        """
        # 1.1.0
        * Works on all channels, not only hidden ones
        # 1.0.0
        * Initial release
        """.trimIndent(),
    )

    System.getenv("GITHUB_REPOSITORY")?.let { github("https://github.com/$it") }

    deploy.set(false)
}
