version = "2.0.0"
description = "Hide channel categories or single channels from the server's channel list, and bring them back any time"

aliucord {
    changelog.set(
        """
        # 2.0.0
        * Hidden rows are now removed from the list itself, so no empty gaps and the server header is never touched
        # 1.0.0
        * Initial release
        """.trimIndent(),
    )

    System.getenv("GITHUB_REPOSITORY")?.let { github("https://github.com/$it") }

    deploy.set(false)
}
