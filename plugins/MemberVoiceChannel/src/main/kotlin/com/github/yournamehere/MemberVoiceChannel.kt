package com.github.yournamehere

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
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
import com.discord.models.member.GuildMember
import com.discord.stores.StoreStream
import com.discord.utilities.channel.ChannelSelector
import com.discord.utilities.color.ColorCompat
import com.discord.views.CheckedSetting
import com.discord.widgets.channels.memberlist.adapter.ChannelMembersListAdapter
import com.discord.widgets.channels.memberlist.adapter.ChannelMembersListViewHolderMember
import com.discord.widgets.user.usersheet.WidgetUserSheet
import com.discord.widgets.user.usersheet.WidgetUserSheetViewModel
import com.lytefast.flexinput.R
import rx.Subscription
import java.lang.ref.WeakReference
import java.util.WeakHashMap

private val ChannelMembersListViewHolderMember.binding
    by accessField<WidgetChannelMembersListItemUserBinding>()

@AliucordPlugin(requiresRestart = false)
@Suppress("unused")
class MemberVoiceChannel : Plugin() {
    private class Row(var guildId: Long, var userId: Long, val originalHeight: Int, val originalMinHeight: Int)

    private val labelId = View.generateViewId()
    private val mainHandler = Handler(Looper.getMainLooper())

    // The voice channel card currently shown inside a user profile sheet
    private val profileCardId = View.generateViewId()
    private var profileCard = WeakReference<LinearLayout>(null)
    private var profileUserId = 0L
    private var profileSheet = WeakReference<WidgetUserSheet>(null)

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

        patcher.after<WidgetUserSheet>(
            "configureUI",
            WidgetUserSheetViewModel.ViewState::class.java,
        ) { param ->
            val viewState = param.args[0] as? WidgetUserSheetViewModel.ViewState.Loaded ?: return@after
            profileSheet = WeakReference(this)
            bindProfile(WidgetUserSheet.`access$getBinding$p`(this).root, viewState.user.id)
        }
    }

    override fun stop(context: Context) {
        patcher.unpatchAll()
        profileCard.get()?.visibility = View.GONE
        profileCard.clear()
        profileSheet.clear()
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

    private fun bindProfile(root: View, userId: Long) {
        val content = root.findViewById<LinearLayout>(Utils.getResId("user_sheet_content", "id")) ?: return
        var card = content.findViewById<LinearLayout>(profileCardId)
        if (card == null) {
            val context = content.context
            card = LinearLayout(context).apply {
                id = profileCardId
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.START
                visibility = View.GONE
                setBackgroundColor(0x1A808080)
                setPadding(16.dp, 12.dp, 16.dp, 12.dp)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { setMargins(12.dp, 8.dp, 12.dp, 8.dp) }

                TextView(context, null, 0, R.i.UiKit_TextView_Semibold).addTo(this) { tag = TAG_TITLE }
                TextView(context).addTo(this) {
                    tag = TAG_MEMBERS
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setTextColor(ColorCompat.getThemedColor(context, R.b.colorTextMuted))
                }
                Button(context).addTo(this) {
                    tag = TAG_JOIN
                    isAllCaps = false
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = 8.dp }
                }
            }

            // Place it just above the "About me" card when possible, otherwise at the end
            val about = content.findViewById<View>(Utils.getResId("about_me_card", "id"))
            val index = if (about != null && about.parent === content) content.indexOfChild(about) else -1
            if (index >= 0) content.addView(card, index) else content.addView(card)
        }

        profileCard = WeakReference(card)
        profileUserId = userId

        val guildId = StoreStream.getGuildSelected().selectedGuildId
        if (guildId > 0L) observeGuild(guildId)
        renderProfile()
    }

    private fun renderProfile() {
        val card = profileCard.get() ?: return
        if (!settings.getBool(KEY_PROFILE, true)) {
            card.visibility = View.GONE
            return
        }

        // Prefer the server that is currently open, then any other observed server
        val selected = StoreStream.getGuildSelected().selectedGuildId
        val guildId = if (voiceChannels[selected]?.containsKey(profileUserId) == true) selected
        else voiceChannels.entries.firstOrNull { it.value.containsKey(profileUserId) }?.key

        val channelId = guildId?.let { voiceChannels[it]?.get(profileUserId) }
        if (guildId == null || channelId == null) {
            card.visibility = View.GONE
            return
        }

        val channel = StoreStream.getChannels().getChannel(channelId)
        val name = if (channel == null) "روم غير معروف" else ChannelWrapper(channel).name

        val everyone = voiceChannels[guildId].orEmpty().filterValues { it == channelId }.keys
        val names = everyone.take(MAX_NAMES).map { id ->
            val user = StoreStream.getUsers().users[id]
            if (user == null) "؟" else GuildMember.getNickOrUsername(StoreStream.getGuilds().getMember(guildId, id), user)
        }
        val extra = everyone.size - names.size

        card.findViewWithTag<TextView>(TAG_TITLE)?.text = "🔊 $name"
        card.findViewWithTag<TextView>(TAG_MEMBERS)?.text =
            names.joinToString("، ") + if (extra > 0) " +$extra" else ""
        card.findViewWithTag<Button>(TAG_JOIN)?.apply {
            // Always enabled: hidden channels revealed by other plugins can still be opened
            isEnabled = channel != null
            text = "انضمام إلى الروم"
            setOnClickListener {
                if (channel == null) return@setOnClickListener
                joinVoice(channelId, channel)
            }
        }
        card.visibility = View.VISIBLE
    }

    // The join method name is looked up at runtime, because it could not be verified against the
    // Discord version in use. On failure the real method names are logged and shown for debugging.
    private fun joinVoice(channelId: Long, channel: com.discord.api.channel.Channel) {
        try {
            val store = StoreStream::class.java.getMethod("getVoiceChannelSelected").invoke(null)
            val method = store!!.javaClass.methods.firstOrNull {
                it.name == "selectVoiceChannel" && it.parameterTypes.size == 1 &&
                    it.parameterTypes[0] == java.lang.Long.TYPE
            }
            if (method == null) {
                val names = store.javaClass.methods.map { it.name }.distinct().sorted().joinToString()
                logger.error("selectVoiceChannel not found. Methods: $names", null)
                logger.errorToast("لم أجد دالة الانضمام. الدوال: ${names.take(300)}")
                ChannelSelector.getInstance().selectChannel(channel, null, null)
            } else {
                method.invoke(store, channelId)
                logger.infoToast("جاري الانضمام إلى الروم...")
            }
            profileSheet.get()?.dismiss()
        } catch (e: Throwable) {
            logger.error("Failed to join voice channel", e)
            logger.errorToast("فشل الانضمام: ${e.cause?.message ?: e.message}")
        }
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
                renderProfile()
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
            addSwitch("إظهار الروم في بروفايل العضو", KEY_PROFILE, true)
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
        const val KEY_PROFILE = "showInProfile"
        const val TAG_TITLE = "mvc_title"
        const val TAG_MEMBERS = "mvc_members"
        const val TAG_JOIN = "mvc_join"
        const val MAX_NAMES = 8
        const val UNSET = -1
        const val CHAIN_PACKED = 2
    }
}
