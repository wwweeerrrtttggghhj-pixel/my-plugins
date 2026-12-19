package com.github.yournamehere

import android.content.Context
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.aliucord.Utils
import com.aliucord.annotations.AliucordPlugin
import com.aliucord.api.CommandsAPI.CommandResult
import com.aliucord.entities.Plugin
import com.aliucord.patcher.after
import com.aliucord.utils.DimenUtils.dp
import com.aliucord.widgets.BottomSheet
import com.aliucord.wrappers.ChannelWrapper
import com.discord.api.channel.Channel
import com.discord.databinding.WidgetChannelsListItemActionsBinding
import com.discord.stores.StoreStream
import com.discord.views.CheckedSetting
import com.discord.widgets.channels.list.WidgetChannelsListAdapter
import com.discord.widgets.channels.list.WidgetChannelsListItemChannelActions
import com.discord.widgets.channels.list.items.ChannelListItem
import com.discord.widgets.channels.list.items.ChannelListItemCategory
import com.discord.widgets.channels.list.items.ChannelListItemStageAudienceCount
import com.discord.widgets.channels.list.items.ChannelListItemStageVoiceChannel
import com.discord.widgets.channels.list.items.ChannelListItemTextChannel
import com.discord.widgets.channels.list.items.ChannelListItemThread
import com.discord.widgets.channels.list.items.ChannelListItemVoiceChannel
import com.discord.widgets.channels.list.items.ChannelListItemVoiceUser
import com.lytefast.flexinput.R
import org.json.JSONArray
import java.util.WeakHashMap

@AliucordPlugin(requiresRestart = false)
@Suppress("unused")
class ChannelHider : Plugin() {
    // The row's channel is kept so the row can be re-evaluated whenever the hidden list changes
    private class Row(var channel: Channel)

    private class Known(val id: Long, val guildId: Long, val guild: String, val label: String, val isCategory: Boolean)

    private val rows = WeakHashMap<View, Row>()
    private val originalHeights = WeakHashMap<View, Int>()
    private val hiddenByUs = WeakHashMap<View, Boolean>()

    // Ids of categories and channels the user chose to hide
    private val hidden = HashSet<Long>()

    // Everything seen in the channel list, saved so the settings sheet works after a restart
    private val known = LinkedHashMap<Long, Known>()
    private var revealAll = false

    init {
        settingsTab = SettingsTab(Sheet::class.java, SettingsTab.Type.BOTTOM_SHEET).withArgs(this)
    }

    override fun start(context: Context) {
        settings.getString(KEY_HIDDEN, "").split(",").mapNotNullTo(hidden) { it.toLongOrNull() }
        try {
            val arr = JSONArray(settings.getString(KEY_KNOWN, "[]"))
            for (i in 0 until arr.length()) {
                val p = arr.getString(i).split("|", limit = 5)
                if (p.size == 5) known[p[0].toLong()] = Known(p[0].toLong(), p[1].toLong(), p[2], p[3], p[4] == "1")
            }
        } catch (e: Throwable) {
            logger.error("Failed to read saved channels", e)
        }

        // Every kind of row that belongs to a channel is hooked, so children of a hidden category
        // and the people inside a hidden voice channel disappear together with it
        hookRow<WidgetChannelsListAdapter.ItemChannelCategory> { (it as? ChannelListItemCategory)?.channel }
        hookRow<WidgetChannelsListAdapter.ItemChannelText> { (it as? ChannelListItemTextChannel)?.channel }
        hookRow<WidgetChannelsListAdapter.ItemChannelVoice> { (it as? ChannelListItemVoiceChannel)?.channel }
        hookRow<WidgetChannelsListAdapter.ItemChannelStageVoice> { (it as? ChannelListItemStageVoiceChannel)?.channel }
        hookRow<WidgetChannelsListAdapter.ItemChannelThread> { (it as? ChannelListItemThread)?.channel }
        hookRow<WidgetChannelsListAdapter.ItemVoiceUser> { (it as? ChannelListItemVoiceUser)?.channel }
        hookRow<WidgetChannelsListAdapter.ItemStageChannelAudienceCount> { (it as? ChannelListItemStageAudienceCount)?.channel }

        // Long-press a channel or category -> "hide" entry in the menu
        patcher.after<WidgetChannelsListItemChannelActions>(
            "configureUI",
            WidgetChannelsListItemChannelActions.Model::class.java,
        ) { param ->
            try {
                val model = param.args[0] as? WidgetChannelsListItemChannelActions.Model ?: return@after
                val channel = model.channel
                val id = ChannelWrapper(channel).id

                val binding = WidgetChannelsListItemChannelActions::class.java.getDeclaredMethod("getBinding")
                    .apply { isAccessible = true }
                    .invoke(this) as WidgetChannelsListItemActionsBinding
                val root = binding.root as ViewGroup
                val container = root.getChildAt(0) as? LinearLayout ?: return@after
                if (container.findViewWithTag<View>(TAG_BUTTON) != null) return@after

                container.addView(
                    TextView(root.context, null, 0, R.i.UiKit_Settings_Item).apply {
                        tag = TAG_BUTTON
                        text = if (intField(channel, "type") == TYPE_CATEGORY) "إخفاء هذا القسم" else "إخفاء هذي القناة"
                        setPadding(16.dp, 14.dp, 16.dp, 14.dp)
                        setOnClickListener {
                            dismiss()
                            remember(channel)
                            hidden.add(id)
                            saveHidden()
                            refreshAll()
                            Utils.showToast("تم الإخفاء. ترجعه من إعدادات البلوقن أو بالأمر /unhideall")
                        }
                    },
                )
            } catch (e: Throwable) {
                logger.error("Failed to add hide entry", e)
            }
        }

        commands.registerCommand("unhideall", "Bring back every hidden channel and category") {
            hidden.clear()
            saveHidden()
            Utils.mainThread.post { refreshAll() }
            CommandResult("تم إرجاع كل القنوات والأقسام المخفية", null, false)
        }
        commands.registerCommand("showhidden", "Temporarily show or hide the channels you hid") {
            revealAll = !revealAll
            Utils.mainThread.post { refreshAll() }
            CommandResult(if (revealAll) "تم إظهار المخفي مؤقتاً" else "رجع الإخفاء", null, false)
        }
    }

    override fun stop(context: Context) {
        patcher.unpatchAll()
        revealAll = true
        refreshAll()
        rows.clear()
    }

    private inline fun <reified T : Any> hookRow(crossinline channelOf: (ChannelListItem) -> Channel?) {
        patcher.after<T>("onConfigure", Int::class.javaPrimitiveType!!, ChannelListItem::class.java) { param ->
            try {
                val channel = channelOf(param.args[1] as ChannelListItem) ?: return@after
                val itemView = (this as RecyclerView.ViewHolder).itemView
                rows.getOrPut(itemView) { Row(channel) }.channel = channel
                if (this is WidgetChannelsListAdapter.ItemChannelCategory ||
                    this is WidgetChannelsListAdapter.ItemChannelText ||
                    this is WidgetChannelsListAdapter.ItemChannelVoice ||
                    this is WidgetChannelsListAdapter.ItemChannelStageVoice
                ) remember(channel)
                apply(itemView, rows[itemView]!!)
            } catch (e: Throwable) {
                logger.error("ChannelHider row failed", e)
            }
        }
    }

    // ---- reading channel fields (the Channel class is obfuscated, so by field name) ------------------

    private fun longField(channel: Channel, name: String): Long = try {
        channel.javaClass.getDeclaredField(name).apply { isAccessible = true }.getLong(channel)
    } catch (e: Throwable) {
        0L
    }

    private fun intField(channel: Channel, name: String): Int = try {
        channel.javaClass.getDeclaredField(name).apply { isAccessible = true }.getInt(channel)
    } catch (e: Throwable) {
        0
    }

    // True when the channel, its category, or (for threads) its parent channel's category was hidden
    private fun isHiddenChannel(channel: Channel): Boolean {
        if (hidden.isEmpty()) return false
        if (ChannelWrapper(channel).id in hidden) return true
        val parentId = longField(channel, "parentId")
        if (parentId != 0L) {
            if (parentId in hidden) return true
            val parent = StoreStream.getChannels().getChannel(parentId)
            if (parent != null && longField(parent, "parentId") in hidden) return true
        }
        return false
    }

    private fun remember(channel: Channel) {
        val w = ChannelWrapper(channel)
        val isCategory = intField(channel, "type") == TYPE_CATEGORY
        val type = intField(channel, "type")
        val prefix = when {
            isCategory -> "📁 "
            type == 2 -> "🔊 "
            type == 13 -> "🎙️ "
            else -> "# "
        }
        val guild = StoreStream.getGuilds().getGuild(w.guildId)?.name ?: "؟"
        val entry = Known(w.id, w.guildId, guild, prefix + (w.name ?: ""), isCategory)
        val old = known[w.id]
        if (old != null && old.label == entry.label && old.guild == entry.guild) return
        known[w.id] = entry
        val arr = JSONArray()
        known.values.forEach { arr.put("${it.id}|${it.guildId}|${it.guild}|${it.label}|${if (it.isCategory) 1 else 0}") }
        settings.setString(KEY_KNOWN, arr.toString())
    }

    // ---- hiding ---------------------------------------------------------------------------------------

    private fun apply(view: View, row: Row) {
        val hide = !revealAll && isHiddenChannel(row.channel)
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

    private fun saveHidden() {
        settings.setString(KEY_HIDDEN, hidden.joinToString(","))
    }

    class Sheet(private val plugin: ChannelHider) : BottomSheet() {
        override fun onViewCreated(view: View, bundle: Bundle?) {
            super.onViewCreated(view, bundle)
            val context = requireContext()

            addSwitch("إظهار المخفي مؤقتاً", plugin.revealAll) { on ->
                plugin.revealAll = on
                plugin.refreshAll()
            }

            TextView(context).apply {
                text = "المخفي: ${plugin.hidden.size}"
                setPadding(16.dp, 12.dp, 16.dp, 4.dp)
                addView(this)
            }
            TextView(context).apply {
                text = "إرجاع الكل"
                setPadding(16.dp, 10.dp, 16.dp, 10.dp)
                setOnClickListener {
                    plugin.hidden.clear()
                    plugin.saveHidden()
                    plugin.refreshAll()
                    dismiss()
                }
                addView(this)
            }

            TextView(context).apply {
                text = "فعّل أي قسم أو قناة عشان تختفي. إخفاء القسم يخفي كل قنواته:"
                setPadding(16.dp, 12.dp, 16.dp, 8.dp)
                addView(this)
            }

            if (plugin.known.isEmpty()) {
                TextView(context).apply {
                    text = "ما ظهرت قنوات بعد. افتح قائمة قنوات السيرفر ثم ارجع هنا."
                    setPadding(16.dp, 8.dp, 16.dp, 8.dp)
                    addView(this)
                }
            }

            // Grouped by server so same-named channels in different servers are not confused
            val grouped = plugin.known.values.groupBy { it.guild }
            for ((guild, items) in grouped.entries.sortedBy { it.key }) {
                TextView(context).apply {
                    text = guild
                    setPadding(16.dp, 16.dp, 16.dp, 4.dp)
                    addView(this)
                }
                for (item in items) {
                    val id = item.id
                    addSwitch(item.label, id in plugin.hidden) { on ->
                        if (on) plugin.hidden.add(id) else plugin.hidden.remove(id)
                        plugin.saveHidden()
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
        const val KEY_HIDDEN = "hidden"
        const val KEY_KNOWN = "known"
        const val TAG_BUTTON = "channel_hider_button"
        const val TYPE_CATEGORY = 4
    }
}
