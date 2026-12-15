version = "1.0.1"
description = "Mark every server and DM as read with one tap or the /readall command"

aliucord {
    changelog.set(
        """
        # 1.0.1
        * Fix menu entry not showing
        # 1.0.0
        * Initial release
        """.trimIndent(),
    )

    System.getenv("GITHUB_REPOSITORY")?.let { github("https://github.com/$it") }

    deploy.set(false)
}
