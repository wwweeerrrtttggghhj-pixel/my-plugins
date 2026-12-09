version = "2.1.0"
description = "Shows every badge of a profile, including the new ones the old app does not know"

aliucord {
    changelog.set(
        """
        # 2.1.0
        * Fixes duplicate badges, caches results with expiry, optional hiding of Nitro tenure badges
        # 2.0.0
        * Badges now appear in the profile header, next to the Nitro and boost badges
        # 1.0.0
        * Initial release
        """.trimIndent(),
    )

    System.getenv("GITHUB_REPOSITORY")?.let { github("https://github.com/$it") }

    deploy.set(false)
}
