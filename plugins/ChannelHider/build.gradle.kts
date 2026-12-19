version = "3.0.0"
description = "Collapse and expand categories and voice channels in the channel list; names stay, contents fold away"

aliucord {
    changelog.set(
        """
        # 3.0.0
        * Reworked: categories use Discord's own collapse, voice channels fold their members; nothing is removed
        # 2.0.0
        * Hidden rows are now removed from the list itself, so no empty gaps and the server header is never touched
        # 1.0.0
        * Initial release
        """.trimIndent(),
    )

    System.getenv("GITHUB_REPOSITORY")?.let { github("https://github.com/$it") }

    deploy.set(false)
}
