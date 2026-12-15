package com.github.yournamehere

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.aliucord.Utils
import com.aliucord.annotations.AliucordPlugin
import com.aliucord.entities.Plugin
import com.aliucord.fragments.SettingsPage
import com.aliucord.patcher.after
import com.aliucord.utils.DimenUtils.dp
import com.aliucord.utils.RxUtils.subscribe
import com.aliucord.wrappers.ChannelWrapper
import com.aliucord.wrappers.GuildRoleWrapper.Companion.name
import com.aliucord.wrappers.GuildRoleWrapper.Companion.permissions
import com.discord.api.channel.Channel
import com.discord.api.voice.state.VoiceState
import com.discord.models.member.GuildMember
import com.discord.stores.StoreStream
import com.discord.widgets.channels.list.WidgetChannelsListItemChannelActions
import com.lytefast.flexinput.R
import rx.Subscription

/**
 * Long-press a channel you can see and tap "معلومات القناة" to get its roles, people with special
 * access and, for voice channels, who is inside right now. Hidden channels are not handled on purpose.
 */
@AliucordPlugin(requiresRestart = false)
@Suppress("unused")
class ChannelPermissionsViewer : Plugin() {
    override fun start(context: Context) {
        patcher.after<WidgetChannelsListItemChannelActions>(
            "configureUI",
            WidgetChannelsListItemChannelActions.Model::class.java,
        ) { _ ->
            try {
                val root = this.view as? ViewGroup ?: return@after
                if (root.findViewWithTag<View>(TAG_BUTTON) != null) return@after
                val channelId = arguments?.getLong(intentExtraName()) ?: return@after
                if (channelId == 0L) return@after

                val container = findVerticalContainer(root) ?: return@after
                TextView(root.context, null, 0, R.i.UiKit_Settings_Item).apply {
                    tag = TAG_BUTTON
                    text = "معلومات القناة"
                    setPadding(16.dp, 14.dp, 16.dp, 14.dp)
                    setOnClickListener {
                        this@after.dismiss()
                        open(root.context, channelId)
                    }
                    container.addView(this)
                }
            } catch (e: Throwable) {
                logger.error("Failed to add channel info button", e)
            }
        }
    }

    override fun stop(context: Context) {
        patcher.unpatchAll()
    }

    private fun intentExtraName(): String =
        WidgetChannelsListItemChannelActions::class.java.getDeclaredField("INTENT_EXTRA_CHANNEL_ID")
            .apply { isAccessible = true }
            .get(null) as String

    private fun findVerticalContainer(v: View): LinearLayout? {
        if (v is LinearLayout && v.orientation == LinearLayout.VERTICAL && v.childCount > 1) return v
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) findVerticalContainer(v.getChildAt(i))?.let { return it }
        }
        return null
    }

    private fun open(context: Context, channelId: Long) {
        try {
            Utils.openPageWithProxy(context, InfoPage(channelId))
        } catch (e: Throwable) {
            logger.errorToast("تعذر فتح الصفحة", e)
        }
    }

    private class Person(val id: Long, val name: String, val flags: String)
    private class RoleRow(val id: Long, val name: String, val perms: Long)
    private class Overwrite(val id: Long, val isRole: Boolean, val allow: Long, val deny: Long)

    class InfoPage(private val channelId: Long) : SettingsPage() {
        private var subscription: Subscription? = null
        private var nowContainer: LinearLayout? = null

        override fun onViewBound(view: View) {
            super.onViewBound(view)
            setActionBarTitle("معلومات القناة")

            val channel = StoreStream.getChannels().getChannel(channelId)
            if (channel == null) {
                header("ما قدرت ألقى القناة")
                return
            }
            val wrapper = ChannelWrapper(channel)
            val type = intField(channel, "type")
            val isVoice = type == 2 || type == 13
            setActionBarSubtitle(wrapper.name ?: "")

            try {
                renderBasics(channel, isVoice)
                if (isVoice) renderNow(channel, wrapper.guildId)
                renderPermissions(channel, wrapper.guildId, isVoice)
            } catch (e: Throwable) {
                header("حدث خطأ أثناء قراءة المعلومات")
            }
        }

        override fun onDestroyView() {
            subscription?.unsubscribe()
            subscription = null
            super.onDestroyView()
        }

        // ---- basic info -------------------------------------------------------------------------------

        private fun renderBasics(channel: Channel, isVoice: Boolean) {
            header(if (isVoice) "روم صوتي" else "قناة نصية")
            if (isVoice) {
                val limit = intField(channel, "userLimit")
                line("الحد الأقصى للأعضاء: ${if (limit > 0) limit.toString() else "بدون حد"}")
                val bitrate = intField(channel, "bitrate")
                if (bitrate > 0) line("جودة الصوت: ${bitrate / 1000} kbps")
            }
        }

        // ---- who is inside now (voice only) -------------------------------------------------------------

        private fun renderNow(channel: Channel, guildId: Long) {
            val title = header("الموجودون الحين")
            val box = LinearLayout(requireContext()).apply { orientation = LinearLayout.VERTICAL }
            nowContainer = box
            addView(box)

            // The store keeps emitting, so the list updates by itself while the page is open
            subscription = StoreStream.getVoiceStates().observe(guildId).subscribe {
                val states = this
                Utils.mainThread.post { fillNow(title, box, states) }
            }
        }

        private fun fillNow(title: TextView, box: LinearLayout, states: Map<Long, VoiceState>) {
            try {
                if (!isAdded) return
                box.removeAllViews()
                val inside = states.values.filter { (field(it, "channelId") as? Long) == channelId }
                title.text = "الموجودون الحين (${inside.size})"
                if (inside.isEmpty()) {
                    box.addView(makeLine("ما فيه أحد"))
                    return
                }

                val guildId = ChannelWrapper(StoreStream.getChannels().getChannel(channelId) ?: return).guildId
                val rows = inside.map { state ->
                    val userId = field(state, "userId") as Long
                    val user = StoreStream.getUsers().users[userId]
                    val member = StoreStream.getGuilds().getMember(guildId, userId)
                    val name = if (user == null) "مستخدم $userId" else GuildMember.getNickOrUsername(member, user)
                    val flags = buildString {
                        if (bool(state, "selfDeaf") || bool(state, "deaf")) append(" 🔇 ديفن")
                        else if (bool(state, "selfMute") || bool(state, "mute")) append(" 🎙️ ميوت")
                        if (bool(state, "selfVideo")) append(" 📷")
                        if (bool(state, "selfStream")) append(" 🔴 بث")
                    }
                    Person(userId, name, flags)
                }.sortedBy { it.name.lowercase() }

                for (person in rows) {
                    val userId = person.id
                    makeLine(person.name + person.flags).apply {
                        setOnClickListener {
                            try {
                                com.discord.widgets.user.usersheet.WidgetUserSheet.Companion.`show$default`(
                                    com.discord.widgets.user.usersheet.WidgetUserSheet.Companion,
                                    userId, 0L, parentFragmentManager, guildId, null, null, null, 112, null,
                                )
                            } catch (e: Throwable) {
                                // Profile could not be opened
                            }
                        }
                        box.addView(this)
                    }
                }
            } catch (e: Throwable) {
                box.removeAllViews()
                box.addView(makeLine("تعذر قراءة الموجودين"))
            }
        }

        // ---- roles and special access -----------------------------------------------------------------

        private fun renderPermissions(channel: Channel, guildId: Long, isVoice: Boolean) {
            val roles = StoreStream.getGuilds().roles[guildId] ?: emptyMap()
            val overwrites = readOverwrites(channel)
            val roleOw = overwrites.filter { it.isRole }.associateBy { it.id }
            val memberOw = overwrites.filter { !it.isRole }
            val everyoneBase = roles[guildId]?.permissions ?: 0L

            fun effective(roleId: Long): Long {
                val base = everyoneBase or (roles[roleId]?.permissions ?: 0L)
                if (base and ADMIN != 0L) return ALL
                var p = base
                roleOw[guildId]?.let { p = (p and it.deny.inv()) or it.allow }
                if (roleId != guildId) roleOw[roleId]?.let { p = (p and it.deny.inv()) or it.allow }
                return p
            }

            val rows = roles.entries.filter { it.key != guildId }
                .map { (id, role) -> RoleRow(id, role.name, effective(id)) }

            // For voice the key question is who can enter; for text who can write
            val act = if (isVoice) CONNECT else SEND
            val actName = if (isVoice) "يدخل" else "يكتب"

            val full = rows.filter { it.perms and VIEW != 0L && it.perms and act != 0L }.sortedBy { it.name.lowercase() }
            val viewOnly = rows.filter { it.perms and VIEW != 0L && it.perms and act == 0L }.sortedBy { it.name.lowercase() }
            val denied = rows.filter { it.perms and VIEW == 0L }.sortedWith(
                compareByDescending<RoleRow> { (roleOw[it.id]?.deny ?: 0L) and VIEW != 0L }.thenBy { it.name.lowercase() },
            )

            note("تقدير محسوب من صلاحيات الرولات والتجاوزات. قد يختلف عن الواقع في حالات خاصة (مالك، أدمن، ترتيب الرولات).")

            val every = effective(guildId)
            header("@everyone")
            line(
                when {
                    every and VIEW == 0L -> "ما يشوف القناة"
                    every and act != 0L -> "يشوف و$actName"
                    else -> "يشوف بس، ما $actName"
                },
            )

            section("رولات تشوف و$actName", full.map { it.name })
            section("رولات تشوف بس", viewOnly.map { it.name })
            section(
                "رولات ما تشوف القناة",
                denied.map { it.name + if ((roleOw[it.id]?.deny ?: 0L) and VIEW != 0L) " (منع صريح)" else "" },
            )

            header("أشخاص لهم صلاحية خاصة (${memberOw.size})")
            if (memberOw.isEmpty()) line("ما فيه") else memberOw.take(MAX_ROWS).forEach { ow ->
                val user = StoreStream.getUsers().users[ow.id]
                line("${user?.username ?: "مستخدم ${ow.id}"}: ${describe(ow, act, actName)}")
            }
            more(memberOw.size)
        }

        private fun section(title: String, names: List<String>) {
            header("$title (${names.size})")
            if (names.isEmpty()) line("ما فيه") else names.take(MAX_ROWS).forEach { line(it) }
            more(names.size)
        }

        private fun describe(ow: Overwrite, act: Long, actName: String): String {
            val parts = ArrayList<String>()
            when {
                ow.allow and VIEW != 0L -> parts.add("يشوف ✅")
                ow.deny and VIEW != 0L -> parts.add("ما يشوف ❌")
            }
            when {
                ow.allow and act != 0L -> parts.add("$actName ✅")
                ow.deny and act != 0L -> parts.add("ما $actName ❌")
            }
            return if (parts.isEmpty()) "بدون تغيير على المشاهدة أو الدخول" else parts.joinToString(" • ")
        }

        // ---- reflection helpers (the model classes are obfuscated, so fields are read by name) ------------

        private fun readOverwrites(channel: Channel): List<Overwrite> {
            val list = channel.javaClass.getDeclaredField("permissionOverwrites")
                .apply { isAccessible = true }.get(channel) as? List<*> ?: return emptyList()
            return list.mapNotNull { ow ->
                if (ow == null) return@mapNotNull null
                val cls = ow.javaClass
                fun long(name: String) = cls.getDeclaredField(name).apply { isAccessible = true }.getLong(ow)
                val type = cls.getDeclaredField("type").apply { isAccessible = true }.get(ow).toString()
                Overwrite(long("id"), type.equals("ROLE", true), long("allow"), long("deny"))
            }
        }

        private fun field(obj: Any, name: String): Any? = try {
            obj.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(obj)
        } catch (e: Throwable) {
            null
        }

        private fun bool(obj: Any, name: String) = field(obj, name) as? Boolean ?: false

        private fun intField(obj: Any, name: String): Int = (field(obj, name) as? Int) ?: 0

        // ---- small view helpers -----------------------------------------------------------------------

        private fun header(text: String): TextView =
            TextView(requireContext(), null, 0, R.i.UiKit_Settings_Item_Header).apply {
                this.text = text
                addView(this)
            }

        private fun makeLine(text: String): TextView =
            TextView(requireContext(), null, 0, R.i.UiKit_Settings_Item).apply {
                this.text = text
                setPadding(16.dp, 8.dp, 16.dp, 8.dp)
            }

        private fun line(text: String) = addView(makeLine(text))

        private fun note(text: String) = line(text)

        private fun more(total: Int) {
            if (total > MAX_ROWS) line("+${total - MAX_ROWS} آخرين")
        }
    }

    private companion object {
        const val TAG_BUTTON = "cpv_button"
        const val MAX_ROWS = 40

        const val ADMIN = 1L shl 3
        const val VIEW = 1L shl 10
        const val SEND = 1L shl 11
        const val CONNECT = 1L shl 20
        const val ALL = -1L
    }
}
