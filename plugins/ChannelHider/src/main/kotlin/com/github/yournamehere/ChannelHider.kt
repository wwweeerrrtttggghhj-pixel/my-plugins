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
import com.discord.utilities.mg_recycler.MGRecyclerAdapterSimple
import com.discord.views.CheckedSetting
import com.discord.widgets.channels.list.WidgetChannelsListAdapter
import com.discord.widgets.channels.list.WidgetChannelsListItemChannelActions
import com.discord.widgets.channels.list.items.ChannelListItem
import com.discord.widgets.channels.list.items.ChannelListItemCategory
import com.discord.widgets.channels.list.items.ChannelListItemStageAudienceCount
import com.discord.widgets.channels.list.items.ChannelListItemStageVoiceChannel
import com.discord.widgets.channels.list.items.ChannelListItemVoiceChannel
import com.discord.widgets.channels.list.items.ChannelListItemVoiceUser
import com.lytefast.flexinput.R
import de.robv.android.xposed.XC_MethodHook
import org.json.JSONArray
import java.lang.ref.WeakReference

/**
 * Collapse / expand for the server's channel list.
 *  - Categories use Discord's own collapse (the arrow, the saved state, tap to toggle); this plugin only adds
 *    shortcuts to collapse or expand them from a menu, the settings and commands.
 *  - Voice channels have no collapse in the app, so it is added here: the channel name stays and the people
 *    inside are taken out of the list while it is collapsed.
 * Nothing is deleted. The server header and every other row are never touched.
 */
@AliucordPlugin(requiresRestart = false)
@Suppress("unused")
class ChannelHider : Plugin() {
    private class Known(val id: Long, val guildId: Long, val guild: String, val label: String, val isCategory: Boolean)

    // Voice channels whose people are currently folded away
    private val collapsedVoice = HashSet<Long>()

    // Categories and voice channels seen in the list, saved so the settings sheet works after a restart
    private val known = LinkedHashMap<Long, Known>()

    // The full list the app last gave the adapter, so voice folding can be re-applied instantly
    private var lastItems: List<ChannelListItem> = emptyList()
    private var adapterRef: WeakReference<WidgetChannelsListAdapter>? = null

    init {
        settingsTab = SettingsTab(Sheet::class.java, SettingsTab.Type.BOTTOM_SHEET).withArgs(this)
    }

    override fun start(context: Context) {
        settings.getString(KEY_VOICE, "").split(",").mapNotNullTo(collapsedVoice) { it.toLongOrNull() }
        try {
            val arr = JSONArray(settings.getString(KEY_KNOWN, "[]"))
            for (i in 0 until arr.length()) {
                val p = arr.getString(i).split("|", limit = 5)
                if (p.size == 5) known[p[0].toLong()] = Known(p[0].toLong(), p[1].toLong(), p[2], p[3], p[4] == "c")
            }
        } catch (e: Throwable) {
            logger.error("Failed to read saved channels", e)
        }

        // Folded voice channels: drop only the rows of the people inside, before the adapter gets the list
        patcher.patch(
            MGRecyclerAdapterSimple::class.java.getDeclaredMethod("setData", List::class.java),
            object : XC_MethodHook() {
                @Suppress("UNCHECKED_CAST")
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val adapter = param.thisObject as? WidgetChannelsListAdapter ?: return
                    try {
                        val items = param.args[0] as? List<ChannelListItem> ?: return
                        lastItems = items
                        adapterRef = WeakReference(adapter)
                        items.forEach { remember(it) }
                        param.args[0] = foldVoice(items)
                    } catch (e: Throwable) {
                        logger.error("ChannelHider failed, showing the full list", e)
                    }
                }
            },
        )

        // A small arrow after the name of a folded voice channel, so it is clear people are hidden
        patcher.after<WidgetChannelsListAdapter.ItemChannelVoice>(
            "onConfigure",
            Int::class.javaPrimitiveType!!,
            ChannelListItem::class.java,
        ) { param ->
            try {
                val channel = (param.args[1] as? ChannelListItemVoiceChannel)?.channel ?: return@after
                val id = ChannelWrapper(channel).id
                if (id !in collapsedVoice) return@after
                val name = ChannelWrapper(channel).name ?: return@after
                val hiddenCount = lastItems.count { it is ChannelListItemVoiceUser && ChannelWrapper(it.channel).id == id }
                val title = findText((this as RecyclerView.ViewHolder).itemView, name) ?: return@after
                title.text = "$name  ◂ $hiddenCount"
            } catch (e: Throwable) {
                logger.error("Failed to mark folded voice channel", e)
            }
        }

        // Long-press menu: collapse / expand the category or fold / unfold the voice channel
        patcher.after<WidgetChannelsListItemChannelActions>(
            "configureUI",
            WidgetChannelsListItemChannelActions.Model::class.java,
        ) { param ->
            try {
                val model = param.args[0] as? WidgetChannelsListItemChannelActions.Model ?: return@after
                val channel = model.channel
                val type = intField(channel, "type")
                val isCategory = type == TYPE_CATEGORY
                val isVoice = type == TYPE_VOICE || type == TYPE_STAGE
                if (!isCategory && !isVoice) return@after

                val binding = WidgetChannelsListItemChannelActions::class.java.getDeclaredMethod("getBinding")
                    .apply { isAccessible = true }
                    .invoke(this) as WidgetChannelsListItemActionsBinding
                val root = binding.root as ViewGroup
                val container = root.getChildAt(0) as? LinearLayout ?: return@after
                if (container.findViewWithTag<View>(TAG_BUTTON) != null) return@after

                val w = ChannelWrapper(channel)
                val collapsed = if (isCategory) isCategoryCollapsed(w.guildId, w.id) else w.id in collapsedVoice
                val label = when {
                    isCategory && collapsed -> "توسيع القسم"
                    isCategory -> "طي القسم"
                    collapsed -> "إظهار الأعضاء"
                    else -> "طي الأعضاء"
                }
                container.addView(
                    TextView(root.context, null, 0, R.i.UiKit_Settings_Item).apply {
                        tag = TAG_BUTTON
                        text = label
                        setPadding(16.dp, 14.dp, 16.dp, 14.dp)
                        setOnClickListener {
                            dismiss()
                            if (isCategory) setCategoryCollapsed(w.guildId, w.id, !collapsed)
                            else setVoiceCollapsed(w.id, !collapsed)
                        }
                    },
                )
            } catch (e: Throwable) {
                logger.error("Failed to add collapse entry", e)
            }
        }

        commands.registerCommand("collapseall", "Collapse every category of this server") {
            val count = setAllCategories(true)
            CommandResult("تم طي $count قسم", null, false)
        }
        commands.registerCommand("expandall", "Expand every category and unfold every voice channel of this server") {
            val count = setAllCategories(false)
            val guildId = StoreStream.getGuildSelected().selectedGuildId
            collapsedVoice.removeAll(known.values.filter { it.guildId == guildId }.map { it.id }.toSet())
            saveVoice()
            refresh()
            CommandResult("تم توسيع $count قسم وإظهار كل الأعضاء", null, false)
        }
    }

    override fun stop(context: Context) {
        patcher.unpatchAll()
        collapsedVoice.clear()
        refresh()
    }

    // ---- categories: Discord's own collapse ---------------------------------------------------------------

    private fun isCategoryCollapsed(guildId: Long, categoryId: Long): Boolean =
        StoreStream.getStoreChannelCategories().collapsedCategories[guildId]?.contains(categoryId) == true

    private fun setCategoryCollapsed(guildId: Long, categoryId: Long, collapsed: Boolean) {
        StoreStream.getStoreChannelCategories().setCollapsedCategory(guildId, categoryId, collapsed)
    }

    private fun setAllCategories(collapsed: Boolean): Int {
        val guildId = StoreStream.getGuildSelected().selectedGuildId
        val categories = known.values.filter { it.guildId == guildId && it.isCategory }
        categories.forEach { setCategoryCollapsed(guildId, it.id, collapsed) }
        return categories.size
    }

    // ---- voice channels: folded by this plugin ------------------------------------------------------------

    private fun setVoiceCollapsed(id: Long, collapsed: Boolean) {
        if (collapsed) collapsedVoice.add(id) else collapsedVoice.remove(id)
        saveVoice()
        refresh()
    }

    private fun foldVoice(items: List<ChannelListItem>): List<ChannelListItem> {
        if (collapsedVoice.isEmpty()) return items
        return items.filter { item ->
            val channel = when (item) {
                is ChannelListItemVoiceUser -> item.channel
                is ChannelListItemStageAudienceCount -> item.channel
                else -> null
            }
            channel == null || ChannelWrapper(channel).id !in collapsedVoice
        }
    }

    // Feeds the last full list back through the hooked setData, which folds it again
    private fun refresh() {
        Utils.mainThread.post {
            try {
                adapterRef?.get()?.setData(lastItems)
            } catch (e: Throwable) {
                logger.error("Failed to refresh the channel list", e)
            }
        }
    }

    private fun saveVoice() {
        settings.setString(KEY_VOICE, collapsedVoice.joinToString(","))
    }

    // ---- bookkeeping ----------------------------------------------------------------------------------

    private fun findText(view: View, text: String): TextView? {
        if (view is TextView && view.text?.toString() == text) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) findText(view.getChildAt(i), text)?.let { return it }
        }
        return null
    }

    private fun intField(channel: Channel, name: String): Int = try {
        channel.javaClass.getDeclaredField(name).apply { isAccessible = true }.getInt(channel)
    } catch (e: Throwable) {
        0
    }

    // Only categories and voice/stage channels matter here; they are remembered for the settings sheet
    private fun remember(item: ChannelListItem) {
        val channel = when (item) {
            is ChannelListItemCategory -> item.channel
            is ChannelListItemVoiceChannel -> item.channel
            is ChannelListItemStageVoiceChannel -> item.channel
            else -> return
        }
        val w = ChannelWrapper(channel)
        val isCategory = item is ChannelListItemCategory
        val guild = StoreStream.getGuilds().getGuild(w.guildId)?.name ?: "؟"
        val label = (if (isCategory) "📁 " else "🔊 ") + (w.name ?: "")
        val old = known[w.id]
        if (old != null && old.label == label && old.guild == guild) return
        known[w.id] = Known(w.id, w.guildId, guild, label, isCategory)
        val arr = JSONArray()
        known.values.forEach { arr.put("${it.id}|${it.guildId}|${it.guild}|${it.label}|${if (it.isCategory) "c" else "v"}") }
        settings.setString(KEY_KNOWN, arr.toString())
    }

    class Sheet(private val plugin: ChannelHider) : BottomSheet() {
        override fun onViewCreated(view: View, bundle: Bundle?) {
            super.onViewCreated(view, bundle)
            val context = requireContext()

            TextView(context).apply {
                text = "الأقسام تُطوى بنظام ديسكورد نفسه (تضغط على القسم يفتح ويقفل). الرومات الصوتية يبقى اسمها وتختفي قائمة الأعضاء تحتها."
                setPadding(16.dp, 12.dp, 16.dp, 8.dp)
                addView(this)
            }

            if (plugin.known.isEmpty()) {
                TextView(context).apply {
                    text = "ما ظهرت أقسام بعد. افتح قائمة قنوات السيرفر ثم ارجع هنا."
                    setPadding(16.dp, 8.dp, 16.dp, 8.dp)
                    addView(this)
                }
            }

            // Grouped by server so same-named items in different servers are not confused
            val grouped = plugin.known.values.groupBy { it.guild }
            for ((guild, items) in grouped.entries.sortedBy { it.key }) {
                TextView(context).apply {
                    text = guild
                    setPadding(16.dp, 16.dp, 16.dp, 4.dp)
                    addView(this)
                }
                for (item in items) {
                    val on = if (item.isCategory) plugin.isCategoryCollapsed(item.guildId, item.id)
                    else item.id in plugin.collapsedVoice
                    addSwitch("${item.label}  (مطوي)", on) { collapse ->
                        if (item.isCategory) plugin.setCategoryCollapsed(item.guildId, item.id, collapse)
                        else plugin.setVoiceCollapsed(item.id, collapse)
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
        const val KEY_VOICE = "collapsedVoice"
        const val KEY_KNOWN = "known2"
        const val TAG_BUTTON = "channel_hider_button"
        const val TYPE_VOICE = 2
        const val TYPE_CATEGORY = 4
        const val TYPE_STAGE = 13
    }
}
