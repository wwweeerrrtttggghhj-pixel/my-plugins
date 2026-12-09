version = "1.0.0"
description = "Long-press any channel, even a hidden one, to see which roles and people can view or write in it"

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
