package com.github.yournamehere

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintLayout
import com.aliucord.Utils
import com.aliucord.annotations.AliucordPlugin
import com.aliucord.api.SettingsAPI
import com.aliucord.entities.Plugin
import com.aliucord.patcher.*
import com.aliucord.utils.DimenUtils.dp
import com.aliucord.utils.RxUtils.subscribe
import com.aliucord.utils.ViewUtils.addTo
import com.aliucord.utils.accessField
import com.aliucord.widgets.BottomSheet
import com.aliucord.wrappers.ChannelWrapper
import com.discord.api.voice.state.VoiceState
import com.discord.databinding.WidgetChannelMembersListItemUserBinding
import com.discord.stores.StoreStream
import com.discord.utilities.color.ColorCompat
import com.discord.views.CheckedSetting
import com.discord.widgets.channels.memberlist.adapter.ChannelMembersListAdapter
import com.discord.widgets.channels.memberlist.adapter.ChannelMembersListViewHolderMember
import com.lytefast.flexinput.R
import rx.Subscription
import java.util.WeakHashMap

private val ChannelMembersListViewHolderMember.binding
    by accessField<WidgetChannelMembersListItemUserBinding>()

@AliucordPlugin(requiresRestart = false)
@Suppress("unused")
class MemberVoiceChannel : Plugin() {
    private class Row(var guildId: Long, var userId: Long, val originalHeight: Int, val originalMinHeight: Int)

    private val labelId = View.generateViewId()
    private val mainHandler = Handler(Looper.getMainLooper())

    // Weak keys: recycled rows can be garbage collected
    private val rows = WeakHashMap<TextView, Row>()

    // guildId -> (userId -> voice channelId). Only touched on the main thread
    private val voiceChannels = HashMap<Long, Map<Long, Long>>()
    private val subscriptions = HashMap<Long, Subscription>()

    // Field names are used because the getter names of VoiceState are obfuscated
    private val userIdField by lazy {
        VoiceState::class.java.getDeclaredField("userId").apply { isAccessible = true }
    }
    private val channelIdField by lazy {
        VoiceState::class.java.getDeclaredField("channelId").apply { isAccessible = true }
    }

    init {
        settingsTab = SettingsTab(Sheet::class.java, SettingsTab.Type.BOTTOM_SHEET).withArgs(settings)
    }

    override fun start(context: Context) {
        patcher.after<ChannelMembersListViewHolderMember>(
            "bind",
            ChannelMembersListAdapter.Item.Member::class.java,
            Function0::class.java,
        ) { param ->
            val member = param.args[0] as ChannelMembersListAdapter.Item.Member
            bindRow(binding, member.guildId ?: 0L, member.userId)
        }
    }

    override fun stop(context: Context) {
        patcher.unpatchAll()
        subscriptions.values.forEach { it.unsubscribe() }
        subscriptions.clear()
        voiceChannels.clear()
        for ((label, row) in rows.entries.toList()) setVisible(label, row, false)
        rows.clear()
    }

    private fun bindRow(binding: WidgetChannelMembersListItemUserBinding, guildId: Long, userId: Long) {
        val layout = binding.a
        val label = layout.findViewById<TextView>(labelId) ?: createLabel(binding)
        val row = rows[label] ?: return

        // Rows are recycled, so always overwrite the owner of this row
        row.guildId = guildId
        row.userId = userId

        if (guildId > 0L) observeGuild(guildId)
        render(label, row)
    }

    private fun createLabel(binding: WidgetChannelMembersListItemUserBinding): TextView {
        val layout = binding.a
        val username: View = binding.f
        val game: View = binding.d
        val context = layout.context

        val label = TextView(context).addTo(layout) {
            id = labelId
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
            setTextColor(ColorCompat.getThemedColor(context, R.b.colorTextMuted))
            layoutParams = ConstraintLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                startToStart = username.id
                endToEnd = ConstraintLayout.LayoutParams.PARENT_ID
                topToBottom = game.id
                bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID
                marginEnd = 16.dp
            }
        }

        // Stack username, status and voice label as one vertically centered column
        username.updateConstraints {
            topToTop = ConstraintLayout.LayoutParams.PARENT_ID
            topToBottom = UNSET
            bottomToBottom = UNSET
            bottomToTop = game.id
            verticalChainStyle = CHAIN_PACKED
        }
        game.updateConstraints {
            topToTop = UNSET
            topToBottom = username.id
            bottomToBottom = UNSET
            bottomToTop = labelId
        }

        val params = layout.layoutParams
        rows[label] = Row(0L, 0L, params?.height ?: ViewGroup.LayoutParams.WRAP_CONTENT, layout.minimumHeight)
        return label
    }

    private fun View.updateConstraints(block: ConstraintLayout.LayoutParams.() -> Unit) {
        val params = layoutParams as ConstraintLayout.LayoutParams
        params.block()
        layoutParams = params
    }

    private fun observeGuild(guildId: Long) {
        if (subscriptions.containsKey(guildId)) return

        subscriptions[guildId] = StoreStream.getVoiceStates().observe(guildId).subscribe {
            // Store emissions may arrive off the main thread, but views must be updated on it
            val states = this
            mainHandler.post { applyVoiceStates(guildId, states) }
        }
    }

    private fun applyVoiceStates(guildId: Long, states: Map<Long, VoiceState>) {
        run {
            try {
                val result = HashMap<Long, Long>()
                for (state in states.values) {
                    val channelId = channelIdField.get(state) as Long? ?: continue
                    result[userIdField.getLong(state)] = channelId
                }
                voiceChannels[guildId] = result

                for ((label, row) in rows.entries.toList()) {
                    if (row.guildId == guildId) render(label, row)
                }
            } catch (e: Throwable) {
                logger.error("Failed to read voice states", e)
            }
        }
    }

    private fun render(label: TextView, row: Row) {
        val channelId = voiceChannels[row.guildId]?.get(row.userId)
        if (channelId == null) {
            setVisible(label, row, false)
            return
        }

        // The channel store also contains channels you cannot access
        val channel = StoreStream.getChannels().getChannel(channelId)
        val name = if (channel == null) "روم غير معروف" else ChannelWrapper(channel).name
        val icon = if (settings.getBool(KEY_ICON, true)) "🔊 " else ""

        label.text = "$icon$name"
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (settings.getBool(KEY_LARGE, false)) 14f else 12f)
        setVisible(label, row, true)
    }

    private fun setVisible(label: TextView, row: Row, visible: Boolean) {
        label.visibility = if (visible) View.VISIBLE else View.GONE

        val layout = label.parent as? View ?: return
        val minRowHeight = 60.dp
        layout.minimumHeight = if (visible) minRowHeight else row.originalMinHeight

        // Grow rows that have a fixed height, and restore them afterwards
        val params = layout.layoutParams ?: return
        if (row.originalHeight > 0) {
            params.height = if (visible) maxOf(row.originalHeight, minRowHeight) else row.originalHeight
            layout.layoutParams = params
        }
    }

    class Sheet(private val settings: SettingsAPI) : BottomSheet() {
        override fun onViewCreated(view: View, bundle: Bundle?) {
            super.onViewCreated(view, bundle)

            addSwitch("إظهار أيقونة الصوت 🔊", KEY_ICON, true)
            addSwitch("تكبير خط اسم الروم", KEY_LARGE, false)
        }

        private fun addSwitch(title: String, key: String, default: Boolean) {
            val switch = Utils.createCheckedSetting(requireContext(), CheckedSetting.ViewType.SWITCH, title, null)
            switch.isChecked = settings.getBool(key, default)
            switch.setOnCheckedListener { settings.setBool(key, !settings.getBool(key, default)) }
            addView(switch)
        }
    }

    private companion object {
        const val KEY_ICON = "showIcon"
        const val KEY_LARGE = "largeText"
        const val UNSET = -1
        const val CHAIN_PACKED = 2
    }
}
