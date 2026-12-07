package com.github.yournamehere

import android.content.Context
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.aliucord.Utils
import com.aliucord.annotations.AliucordPlugin
import com.aliucord.api.CommandsAPI.CommandResult
import com.aliucord.entities.Plugin
import com.aliucord.patcher.after
import com.aliucord.utils.DimenUtils.dp
import com.aliucord.widgets.BottomSheet
import com.aliucord.wrappers.ChannelWrapper
import com.discord.api.channel.Channel
import com.discord.api.permission.Permission
import com.discord.stores.StoreStream
import com.discord.utilities.permissions.PermissionUtils
import com.discord.views.CheckedSetting
import com.discord.widgets.channels.list.WidgetChannelsListAdapter
import com.discord.widgets.channels.list.items.ChannelListItem
import com.discord.widgets.channels.list.items.ChannelListItemTextChannel
import com.discord.widgets.channels.list.items.ChannelListItemVoiceChannel
import org.json.JSONObject
import java.util.WeakHashMap

@AliucordPlugin(requiresRestart = false)
@Suppress("unused")
class HiddenChannelFilter : Plugin() {
    private class Row(var channelId: Long, var guildId: Long)

    private class Entry(val id: Long, val parts: List<String>)

    // Rows of the channel list that are currently bound. Weak keys, so recycled views can be collected
    private val rows = WeakHashMap<View, Row>()
    private val originalHeights = WeakHashMap<View, Int>()
    private val hiddenByUs = WeakHashMap<View, Boolean>()

    private val kept = HashSet<Long>()

    // channelId -> "guildId|server name|channel label", saved so the settings list survives restarts
    private val known = LinkedHashMap<Long, String>()
    private var showAll = false

    init {
        settingsTab = SettingsTab(Sheet::class.java, SettingsTab.Type.BOTTOM_SHEET).withArgs(this)
    }

    override fun start(context: Context) {
        showAll = settings.getBool(KEY_SHOW_ALL, false)
        settings.getString(KEY_KEPT, "").split(",").mapNotNullTo(kept) { it.toLongOrNull() }
        try {
            val json = JSONObject(settings.getString(KEY_KNOWN, "{}"))
            json.keys().forEach { known[it.toLong()] = json.getString(it) }
        } catch (e: Throwable) {
            logger.error("Failed to read known channels", e)
        }

        val hook = { holder: Any, channel: Channel, isVoice: Boolean ->
            val itemView = (holder as androidx.recyclerview.widget.RecyclerView.ViewHolder).itemView
            val wrapper = ChannelWrapper(channel)
            val row = rows.getOrPut(itemView) { Row(wrapper.id, wrapper.guildId) }
            row.channelId = wrapper.id
            row.guildId = wrapper.guildId
            remember(channel, isVoice)
            apply(itemView, row)
        }

        patcher.after<WidgetChannelsListAdapter.ItemChannelText>(
            "onConfigure",
            Int::class.javaPrimitiveType!!,
            ChannelListItem::class.java,
        ) { param ->
            val item = param.args[1] as? ChannelListItemTextChannel ?: return@after
            hook(this, item.channel, false)
        }

        patcher.after<WidgetChannelsListAdapter.ItemChannelVoice>(
            "onConfigure",
            Int::class.javaPrimitiveType!!,
            ChannelListItem::class.java,
        ) { param ->
            val item = param.args[1] as? ChannelListItemVoiceChannel ?: return@after
            hook(this, item.channel, true)
        }

        commands.registerCommand("hidden", "Show or hide the channels you did not choose to keep") {
            showAll = !showAll
            settings.setBool(KEY_SHOW_ALL, showAll)
            Utils.mainThread.post { refreshAll() }
            CommandResult(if (showAll) "تم إظهار كل القنوات المخفية" else "تم إخفاء القنوات غير المهمة", null, false)
        }
    }

    override fun stop(context: Context) {
        patcher.unpatchAll()
        showAll = true
        refreshAll()
        rows.clear()
    }

    // ShowHiddenChannels marks the channels it reveals by appending a zero-width space to their name.
    // As a fallback, a channel the user has no permission to view is also treated as hidden.
    private fun isHidden(channel: Channel): Boolean {
        val wrapper = ChannelWrapper(channel)
        if (wrapper.name?.contains(SHC_SUFFIX) == true) return true
        return try {
            val perms = StoreStream.getPermissions().permissionsByChannel[wrapper.id]
            perms != null && !PermissionUtils.can(Permission.VIEW_CHANNEL, perms)
        } catch (e: Throwable) {
            false
        }
    }

    private fun remember(channel: Channel, isVoice: Boolean) {
        val wrapper = ChannelWrapper(channel)
        val guild = StoreStream.getGuilds().getGuild(wrapper.guildId)?.name ?: "؟"
        val name = (wrapper.name ?: "").replace(SHC_SUFFIX, "")
        val lock = if (isHidden(channel)) "🔒" else ""
        val value = "${wrapper.guildId}|$guild|${if (isVoice) "🔊" else "#"}$lock $name"
        if (known[wrapper.id] == value) return
        known[wrapper.id] = value
        val json = JSONObject()
        known.forEach { (id, v) -> json.put(id.toString(), v) }
        settings.setString(KEY_KNOWN, json.toString())
    }

    // A server is only filtered once at least one of its channels is chosen, so a server is never emptied
    private fun guildHasKept(guildId: Long) = kept.any { known[it]?.substringBefore("|")?.toLongOrNull() == guildId }

    private fun apply(view: View, row: Row) {
        val hide = !showAll && row.channelId !in kept && guildHasKept(row.guildId)
        val params = view.layoutParams ?: return

        if (hide) {
            if (!originalHeights.containsKey(view)) originalHeights[view] = params.height
            hiddenByUs[view] = true
            view.visibility = View.GONE
            params.height = 0
            view.layoutParams = params
        } else if (hiddenByUs.remove(view) != null) {
            view.visibility = View.VISIBLE
            params.height = originalHeights[view] ?: ViewGroup.LayoutParams.WRAP_CONTENT
            view.layoutParams = params
        }
    }

    private fun refreshAll() {
        for ((view, row) in rows.entries.toList()) apply(view, row)
    }

    private fun saveKept() {
        settings.setString(KEY_KEPT, kept.joinToString(","))
    }

    class Sheet(private val plugin: HiddenChannelFilter) : BottomSheet() {
        override fun onViewCreated(view: View, bundle: Bundle?) {
            super.onViewCreated(view, bundle)
            val context = requireContext()

            addSwitch("إظهار كل القنوات المخفية", plugin.showAll) { on ->
                plugin.showAll = on
                plugin.settings.setBool(KEY_SHOW_ALL, on)
                plugin.refreshAll()
            }

            TextView(context).apply {
                text = "فعّل القنوات المهمة فقط (الظاهرة والمخفية). باقي قنوات السيرفر تختفي:"
                setPadding(16.dp, 16.dp, 16.dp, 8.dp)
                addView(this)
            }

            if (plugin.known.isEmpty()) {
                TextView(context).apply {
                    text = "ما ظهرت قنوات بعد. افتح قائمة قنوات السيرفر ثم ارجع هنا."
                    setPadding(16.dp, 8.dp, 16.dp, 8.dp)
                    addView(this)
                }
            }

            // Group by server, so channels with the same name in different servers are not confused
            val grouped = plugin.known.entries
                .map { Entry(it.key, it.value.split("|", limit = 3)) }
                .filter { it.parts.size == 3 }
                .groupBy { it.parts[1] }
            for ((guild, channels) in grouped.entries.sortedBy { it.key }) {
                TextView(context).apply {
                    text = guild
                    setPadding(16.dp, 16.dp, 16.dp, 4.dp)
                    addView(this)
                }
                for (entry in channels.sortedBy { it.parts[2] }) {
                    val id = entry.id
                    addSwitch(entry.parts[2], id in plugin.kept) { on ->
                        if (on) plugin.kept.add(id) else plugin.kept.remove(id)
                        plugin.saveKept()
                        plugin.refreshAll()
                    }
                }
            }
        }

        private fun addSwitch(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
            val item = Utils.createCheckedSetting(requireContext(), CheckedSetting.ViewType.SWITCH, title, null)
            item.isChecked = checked
            item.setOnCheckedListener { onChange(it) }
            addView(item)
        }
    }

    private companion object {
        const val SHC_SUFFIX = "​"
        const val KEY_SHOW_ALL = "showAll"
        const val KEY_KEPT = "kept"
        const val KEY_KNOWN = "known"
    }
}
