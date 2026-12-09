package com.github.yournamehere

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.aliucord.Utils
import com.aliucord.annotations.AliucordPlugin
import com.aliucord.entities.Plugin
import com.aliucord.fragments.SettingsPage
import com.aliucord.patcher.after
import com.aliucord.utils.DimenUtils.dp
import com.aliucord.wrappers.ChannelWrapper
import com.aliucord.wrappers.GuildRoleWrapper.Companion.name
import com.aliucord.wrappers.GuildRoleWrapper.Companion.permissions
import com.discord.api.channel.Channel
import com.discord.api.permission.Permission
import com.discord.stores.StoreStream
import com.discord.utilities.permissions.PermissionUtils
import com.discord.widgets.channels.list.WidgetChannelsListAdapter
import com.discord.widgets.channels.list.WidgetChannelsListItemChannelActions
import com.discord.widgets.channels.list.items.ChannelListItem
import com.discord.widgets.channels.list.items.ChannelListItemTextChannel
import com.discord.widgets.channels.list.items.ChannelListItemVoiceChannel
import com.lytefast.flexinput.R

@AliucordPlugin(requiresRestart = false)
@Suppress("unused")
class ChannelPermissionsViewer : Plugin() {
    override fun start(context: Context) {
        // 1) The normal channel menu (long-press on a visible channel): add a button at the end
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
                    text = "صلاحيات القناة"
                    setPadding(16.dp, 14.dp, 16.dp, 14.dp)
                    setOnClickListener {
                        this@after.dismiss()
                        open(root.context, channelId)
                    }
                    container.addView(this)
                }
            } catch (e: Throwable) {
                logger.error("Failed to add permissions button", e)
            }
        }

        // 2) Hidden channels do not open the normal menu, so long-press on them opens the page directly
        patcher.after<WidgetChannelsListAdapter.ItemChannelText>(
            "onConfigure",
            Int::class.javaPrimitiveType!!,
            ChannelListItem::class.java,
        ) { param ->
            val item = param.args[1] as? ChannelListItemTextChannel ?: return@after
            hookHidden((this as RecyclerView.ViewHolder).itemView, item.channel)
        }
        patcher.after<WidgetChannelsListAdapter.ItemChannelVoice>(
            "onConfigure",
            Int::class.javaPrimitiveType!!,
            ChannelListItem::class.java,
        ) { param ->
            val item = param.args[1] as? ChannelListItemVoiceChannel ?: return@after
            hookHidden((this as RecyclerView.ViewHolder).itemView, item.channel)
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

    // Runs after every other onConfigure hook (including ShowHiddenChannels, which clears the listeners of
    // the channels it reveals), so our long-press is not wiped. A row that has no long-press of its own
    // is one whose listeners were cleared, i.e. a hidden channel, so it gets ours too.
    private fun hookHidden(row: View, channel: Channel) {
        val id = ChannelWrapper(channel).id
        val hidden = isHidden(channel)
        row.post {
            if (hidden || !row.isLongClickable) {
                row.setOnLongClickListener {
                    open(row.context, id)
                    true
                }
            }
        }
    }

    // ShowHiddenChannels appends a zero-width space to names of revealed channels; also check the real permission
    private fun isHidden(channel: Channel): Boolean {
        val wrapper = ChannelWrapper(channel)
        if (wrapper.name?.contains("​") == true) return true
        return try {
            val perms = StoreStream.getPermissions().permissionsByChannel[wrapper.id]
            perms != null && !PermissionUtils.can(Permission.VIEW_CHANNEL, perms)
        } catch (e: Throwable) {
            false
        }
    }

    private fun open(context: Context, channelId: Long) {
        try {
            Utils.openPageWithProxy(context, PermissionsPage(channelId))
        } catch (e: Throwable) {
            logger.errorToast("تعذر فتح الصفحة", e)
        }
    }

    // One permission overwrite of the channel, read by field name because the class is obfuscated
    private class RoleRow(val id: Long, val name: String, val perms: Long)

    private class Overwrite(val id: Long, val isRole: Boolean, val allow: Long, val deny: Long)

    class PermissionsPage(private val channelId: Long) : SettingsPage() {
        override fun onViewBound(view: View) {
            super.onViewBound(view)
            val channel = StoreStream.getChannels().getChannel(channelId)
            if (channel == null) {
                setActionBarTitle("صلاحيات القناة")
                header("ما قدرت ألقى القناة")
                return
            }
            val wrapper = ChannelWrapper(channel)
            val isVoice = channelType(channel).let { it == 2 || it == 13 }
            setActionBarTitle("صلاحيات القناة")
            setActionBarSubtitle((wrapper.name ?: "").replace("​", ""))

            try {
                render(channel, wrapper.guildId, isVoice)
            } catch (e: Throwable) {
                header("حدث خطأ أثناء قراءة الصلاحيات")
            }
        }

        // Channel type read by field name (2 = voice, 13 = stage), since the class is obfuscated
        private fun channelType(channel: Channel): Int = try {
            channel.javaClass.getDeclaredField("type").apply { isAccessible = true }.getInt(channel)
        } catch (e: Throwable) {
            0
        }

        private fun render(channel: Channel, guildId: Long, isVoice: Boolean) {
            val roles = StoreStream.getGuilds().roles[guildId] ?: emptyMap()
            val overwrites = readOverwrites(channel)
            val roleOw = overwrites.filter { it.isRole }.associateBy { it.id }
            val memberOw = overwrites.filter { !it.isRole }

            val view = VIEW
            val keyBits = if (isVoice) listOf(VIEW, CONNECT, SPEAK) else listOf(VIEW, SEND, HISTORY)

            note("هذا تقدير محسوب من صلاحيات الرولات والتجاوزات اللي وصلت لتطبيقك. قد يختلف عن الواقع في حالات خاصة (مالك، أدمن، ترتيب الرولات).")

            val everyoneBase = roles[guildId]?.permissions ?: 0L

            fun effective(roleId: Long): Long {
                val base = everyoneBase or (roles[roleId]?.permissions ?: 0L)
                if (base and ADMIN != 0L) return ALL
                var p = base
                roleOw[guildId]?.let { p = (p and it.deny.inv()) or it.allow }
                if (roleId != guildId) roleOw[roleId]?.let { p = (p and it.deny.inv()) or it.allow }
                return p
            }

            val rows = roles.entries
                .filter { it.key != guildId }
                .map { (id, role) -> RoleRow(id, role.name, effective(id)) }

            val allowed = rows.filter { it.perms and view != 0L }.sortedBy { it.name.lowercase() }
            val deniedAll = rows.filter { it.perms and view == 0L }
            // Roles with an explicit deny in this channel come first, since that is a deliberate choice
            val denied = deniedAll.sortedWith(
                compareByDescending<RoleRow> { (roleOw[it.id]?.deny ?: 0L) and view != 0L }
                    .thenBy { it.name.lowercase() },
            )

            // @everyone
            header("@everyone")
            line(describe(effective(guildId), keyBits))

            header("الرولات المسموح لها (${allowed.size})")
            if (allowed.isEmpty()) line("ما فيه") else allowed.take(MAX_ROWS).forEach {
                line("${it.name}: ${describe(it.perms, keyBits)}")
            }
            more(allowed.size)

            header("الرولات الممنوعة (${denied.size})")
            if (denied.isEmpty()) line("ما فيه") else denied.take(MAX_ROWS).forEach {
                val explicit = (roleOw[it.id]?.deny ?: 0L) and view != 0L
                line("${it.name}${if (explicit) " (منع صريح)" else ""}")
            }
            more(denied.size)

            header("الأشخاص المحددين (${memberOw.size})")
            if (memberOw.isEmpty()) line("ما فيه") else memberOw.take(MAX_ROWS).forEach { ow ->
                val user = StoreStream.getUsers().users[ow.id]
                val name = user?.username ?: "مستخدم ${ow.id}"
                line("$name: ${describeOverwrite(ow, keyBits)}")
            }
            more(memberOw.size)
        }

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

        // What a set of effective permissions allows, among the bits that matter for this channel kind
        private fun describe(perms: Long, bits: List<Long>): String =
            bits.joinToString(" • ") { "${bitName(it)}: ${if (perms and it != 0L) "✅" else "❌"}" }

        private fun describeOverwrite(ow: Overwrite, bits: List<Long>): String {
            val parts = bits.mapNotNull {
                when {
                    ow.allow and it != 0L -> "${bitName(it)} ✅"
                    ow.deny and it != 0L -> "${bitName(it)} ❌"
                    else -> null
                }
            }
            return if (parts.isEmpty()) "بدون تغيير على المشاهدة أو الكتابة" else parts.joinToString(" • ")
        }

        private fun bitName(bit: Long) = when (bit) {
            VIEW -> "المشاهدة"
            SEND -> "الكتابة"
            HISTORY -> "سجل الرسائل"
            CONNECT -> "الدخول"
            SPEAK -> "التحدث"
            else -> "؟"
        }

        private fun header(text: String) {
            TextView(requireContext(), null, 0, R.i.UiKit_Settings_Item_Header).apply {
                this.text = text
                addView(this)
            }
        }

        private fun line(text: String) {
            TextView(requireContext(), null, 0, R.i.UiKit_Settings_Item).apply {
                this.text = text
                setPadding(16.dp, 8.dp, 16.dp, 8.dp)
                addView(this)
            }
        }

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
        const val HISTORY = 1L shl 16
        const val CONNECT = 1L shl 20
        const val SPEAK = 1L shl 21
        const val ALL = -1L
    }
}
