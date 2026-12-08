package com.github.yournamehere

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.view.View
import android.widget.ImageView
import com.aliucord.Http
import com.aliucord.Utils
import com.aliucord.annotations.AliucordPlugin
import com.aliucord.entities.Plugin
import com.aliucord.patcher.after
import com.discord.widgets.user.Badge
import com.discord.widgets.user.profile.UserProfileHeaderView
import com.discord.widgets.user.profile.UserProfileHeaderViewModel
import java.lang.ref.WeakReference
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

@AliucordPlugin(requiresRestart = false)
@Suppress("unused")
class ProfileBadges : Plugin() {
    private class Info(val description: String, val icon: String)

    // userId -> badges from the server, so reopening a profile is instant
    private val cache = ConcurrentHashMap<Long, List<Info>>()
    private val loading = ConcurrentHashMap.newKeySet<Long>()
    private val headers = ConcurrentHashMap<Long, WeakReference<UserProfileHeaderView>>()
    private val bitmaps = ConcurrentHashMap<String, Bitmap>()

    override fun start(context: Context) {
        // The profile header already has a row for Nitro/boost/etc. badges. We append ours to the same row.
        patcher.after<UserProfileHeaderView>(
            "updateViewState",
            UserProfileHeaderViewModel.ViewState.Loaded::class.java,
        ) { param ->
            try {
                val userId = (param.args[0] as UserProfileHeaderViewModel.ViewState.Loaded).user.id
                headers[userId] = WeakReference(this)
                val cached = cache[userId]
                if (cached != null) append(this, cached) else fetch(userId)
            } catch (e: Throwable) {
                logger.error("ProfileBadges header hook failed", e)
            }
        }

        // The row draws badges from a drawable id, which our badges do not have, so we draw the image ourselves
        patcher.after<UserProfileHeaderView.BadgeViewHolder>("bind", Badge::class.java) { param ->
            try {
                val badge = param.args[0] as Badge
                val type = badge.objectType ?: return@after
                if (!type.startsWith(PREFIX)) return@after
                val image = itemView as? ImageView ?: return@after
                load(image, type.removePrefix(PREFIX))
            } catch (e: Throwable) {
                logger.error("ProfileBadges bind failed", e)
            }
        }
    }

    override fun stop(context: Context) {
        patcher.unpatchAll()
        headers.clear()
    }

    private fun fetch(userId: Long) {
        if (!loading.add(userId)) return
        Thread {
            try {
                val data = Http.Request
                    .newDiscordRequest("https://discord.com/api/v9/users/$userId/profile?with_mutual_guilds=false")
                    .execute()
                    .json(Map::class.java)

                val list = (data["badges"] as? List<*>)?.mapNotNull { item ->
                    val map = item as? Map<*, *> ?: return@mapNotNull null
                    val id = map["id"] as? String ?: ""
                    val icon = map["icon"] as? String ?: return@mapNotNull null
                    // Skip badges the old app already draws itself, to avoid showing them twice
                    if (id in KNOWN_IDS) return@mapNotNull null
                    Info(map["description"] as? String ?: "", icon)
                } ?: emptyList()

                cache[userId] = list
                Utils.mainThread.post {
                    headers[userId]?.get()?.let { append(it, list) }
                }
            } catch (e: Throwable) {
                logger.error("Failed to load badges for $userId", e)
            } finally {
                loading.remove(userId)
            }
        }.start()
    }

    @Suppress("UNCHECKED_CAST")
    private fun append(header: UserProfileHeaderView, extra: List<Info>) {
        if (extra.isEmpty()) return
        val adapter = UserProfileHeaderView::class.java.getDeclaredField("badgesAdapter")
            .apply { isAccessible = true }.get(header) ?: return
        val dataField = adapter.javaClass.superclassOrSelf("data")
        val current = (dataField.get(adapter) as? List<Badge>) ?: emptyList()
        if (current.any { it.objectType?.startsWith(PREFIX) == true }) return

        val ours = extra.map { Badge(0, it.description, it.description, false, PREFIX + it.icon) }
        adapter.javaClass.getMethod("setData", List::class.java).invoke(adapter, current + ours)
    }

    private fun Class<*>.superclassOrSelf(field: String): java.lang.reflect.Field {
        var c: Class<*>? = this
        while (c != null) {
            try {
                return c.getDeclaredField(field).apply { isAccessible = true }
            } catch (_: NoSuchFieldException) {
                c = c.superclass
            }
        }
        throw NoSuchFieldException(field)
    }

    private fun load(image: ImageView, icon: String) {
        val url = "https://cdn.discordapp.com/badge-icons/$icon.png"
        image.tag = url
        bitmaps[url]?.let {
            image.setImageBitmap(it)
            return
        }
        image.setImageDrawable(null)
        Thread {
            try {
                val bitmap = URL(url).openStream().use { BitmapFactory.decodeStream(it) } ?: return@Thread
                bitmaps[url] = bitmap
                Utils.mainThread.post {
                    if (image.tag == url) image.setImageBitmap(bitmap)
                }
            } catch (e: Throwable) {
                logger.error("Failed to load badge image", e)
            }
        }.start()
    }

    private companion object {
        const val PREFIX = "pb:"

        // Badge ids the old app already knows and draws by itself
        val KNOWN_IDS = setOf(
            "staff", "partner", "certified_moderator", "hypesquad",
            "hypesquad_house_1", "hypesquad_house_2", "hypesquad_house_3",
            "bug_hunter_level_1", "bug_hunter_level_2", "verified_developer",
            "early_supporter", "premium", "premium_early_supporter",
            "guild_booster_lvl1", "guild_booster_lvl2", "guild_booster_lvl3",
            "guild_booster_lvl4", "guild_booster_lvl5", "guild_booster_lvl6",
            "guild_booster_lvl7", "guild_booster_lvl8", "guild_booster_lvl9",
        )
    }
}
