package com.github.yournamehere

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import com.aliucord.Http
import com.aliucord.Utils
import com.aliucord.annotations.AliucordPlugin
import com.aliucord.entities.Plugin
import com.aliucord.patcher.after
import com.aliucord.utils.DimenUtils.dp
import com.aliucord.widgets.BottomSheet
import com.discord.views.CheckedSetting
import com.discord.widgets.user.Badge
import com.discord.widgets.user.profile.UserProfileHeaderView
import com.discord.widgets.user.profile.UserProfileHeaderViewModel
import java.lang.ref.WeakReference
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

@AliucordPlugin(requiresRestart = false)
@Suppress("unused")
class ProfileBadges : Plugin() {
    private class Info(val id: String, val description: String, val icon: String)

    private class Entry(val time: Long, val ttlMs: Long, val list: List<Info>) {
        fun fresh() = System.currentTimeMillis() - time < ttlMs
    }

    // userId -> badges from the server, so reopening a profile is instant
    private val cache = ConcurrentHashMap<Long, Entry>()
    private val loading = ConcurrentHashMap.newKeySet<Long>()
    private val headers = ConcurrentHashMap<Long, WeakReference<UserProfileHeaderView>>()
    private val bitmaps = ConcurrentHashMap<String, Bitmap>()

    @Volatile
    private var hideTenure = false

    init {
        settingsTab = SettingsTab(Sheet::class.java, SettingsTab.Type.BOTTOM_SHEET).withArgs(this)
    }

    override fun start(context: Context) {
        hideTenure = settings.getBool(KEY_HIDE_TENURE, false)

        // The profile header already has a row for Nitro/boost/etc. badges. We append ours to the same row.
        patcher.after<UserProfileHeaderView>(
            "updateViewState",
            UserProfileHeaderViewModel.ViewState.Loaded::class.java,
        ) { param ->
            try {
                val userId = (param.args[0] as UserProfileHeaderViewModel.ViewState.Loaded).user.id
                headers[userId] = WeakReference(this)
                val entry = cache[userId]
                if (entry != null && entry.fresh()) append(this, entry.list) else fetch(userId)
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
                val image = findImage(itemView) ?: return@after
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

    private fun findImage(v: View): ImageView? {
        if (v is ImageView) return v
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) findImage(v.getChildAt(i))?.let { return it }
        }
        return null
    }

    private fun fetch(userId: Long) {
        if (!loading.add(userId)) return
        Thread {
            var result: Entry
            try {
                val data = Http.Request
                    .newDiscordRequest("https://discord.com/api/v9/users/$userId/profile?with_mutual_guilds=false")
                    .execute()
                    .json(Map::class.java)

                val list = (data["badges"] as? List<*>)?.mapNotNull { item ->
                    val map = item as? Map<*, *> ?: return@mapNotNull null
                    val icon = map["icon"] as? String ?: return@mapNotNull null
                    Info(map["id"] as? String ?: "", map["description"] as? String ?: "", icon)
                } ?: emptyList()

                result = Entry(System.currentTimeMillis(), TTL_OK, list)
            } catch (e: Throwable) {
                logger.error("Failed to load badges for $userId", e)
                // Remember the failure for a short while so a broken request is not repeated on every redraw
                result = Entry(System.currentTimeMillis(), TTL_FAIL, emptyList())
            } finally {
                loading.remove(userId)
            }
            cache[userId] = result
            Utils.mainThread.post {
                headers[userId]?.get()?.let { append(it, result.list) }
            }
        }.start()
    }

    // True for badges the old app already draws by itself (or that would look like a copy of one)
    private fun isDuplicate(info: Info): Boolean {
        val id = info.id
        if (id in KNOWN_IDS) return true
        if (KNOWN_PREFIXES.any { id.startsWith(it) }) return true
        if (hideTenure && id.startsWith(TENURE_PREFIX)) return true
        return false
    }

    @Suppress("UNCHECKED_CAST")
    private fun append(header: UserProfileHeaderView, all: List<Info>) {
        val seenIcons = HashSet<String>()
        val extra = all.filter { !isDuplicate(it) && seenIcons.add(it.icon) }
        if (extra.isEmpty()) return

        val adapter = UserProfileHeaderView::class.java.getDeclaredField("badgesAdapter")
            .apply { isAccessible = true }.get(header) ?: return
        val dataField = findField(adapter.javaClass, "data")
        val current = (dataField.get(adapter) as? List<Badge>) ?: emptyList()

        // Rebuild the list from the app's own badges, so calling this twice never doubles ours
        val own = current.filter { it.objectType?.startsWith(PREFIX) != true }
        val ours = extra.map { Badge(0, it.description, it.description, false, PREFIX + it.icon) }
        adapter.javaClass.getMethod("setData", List::class.java).invoke(adapter, own + ours)
    }

    private fun findField(cls: Class<*>, name: String): java.lang.reflect.Field {
        var c: Class<*>? = cls
        while (c != null) {
            try {
                return c.getDeclaredField(name).apply { isAccessible = true }
            } catch (_: NoSuchFieldException) {
                c = c.superclass
            }
        }
        throw NoSuchFieldException(name)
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

    class Sheet(private val plugin: ProfileBadges) : BottomSheet() {
        override fun onViewCreated(view: View, bundle: Bundle?) {
            super.onViewCreated(view, bundle)
            val context = requireContext()

            val item = Utils.createCheckedSetting(
                context, CheckedSetting.ViewType.SWITCH, "إخفاء شارات مدة النيترو الإضافية", null,
            )
            item.isChecked = plugin.hideTenure
            item.setOnCheckedListener { on ->
                plugin.hideTenure = on
                plugin.settings.setBool(KEY_HIDE_TENURE, on)
            }
            addView(item)

            TextView(context).apply {
                text = "شارة النيترو العادية تظهر من التطبيق نفسه. هذا الخيار يخفي بس شارات مدة الاشتراك (برونزي، فضي...) إذا حسيتها تكرار. اطلع من البروفايل وافتحه عشان يتحدث."
                setPadding(16.dp, 8.dp, 16.dp, 16.dp)
                addView(this)
            }
        }
    }

    private companion object {
        const val PREFIX = "pb:"
        const val TENURE_PREFIX = "premium_tenure"
        const val KEY_HIDE_TENURE = "hideTenure"
        const val TTL_OK = 10 * 60 * 1000L
        const val TTL_FAIL = 60 * 1000L

        // Badge ids the old app already knows and draws by itself
        val KNOWN_IDS = setOf(
            "staff", "partner", "certified_moderator", "hypesquad",
            "verified_developer", "early_supporter", "premium", "premium_early_supporter",
        )
        val KNOWN_PREFIXES = listOf("hypesquad_house", "bug_hunter", "guild_booster")
    }
}
