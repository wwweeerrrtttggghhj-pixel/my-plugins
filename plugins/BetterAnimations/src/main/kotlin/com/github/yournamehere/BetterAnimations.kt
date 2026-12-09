package com.github.yournamehere

import android.content.Context
import android.os.Bundle
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.TextView
import com.aliucord.Utils
import com.aliucord.annotations.AliucordPlugin
import com.aliucord.entities.Plugin
import com.aliucord.patcher.after
import com.aliucord.utils.DimenUtils.dp
import com.aliucord.widgets.BottomSheet
import com.discord.views.CheckedSetting
import com.discord.widgets.channels.list.WidgetChannelListModel
import com.discord.widgets.channels.list.WidgetChannelsList
import com.discord.widgets.chat.list.WidgetChatList
import com.discord.widgets.chat.list.model.WidgetChatListModel

@AliucordPlugin(requiresRestart = false)
@Suppress("unused")
class BetterAnimations : Plugin() {
    private enum class Style(val label: String) {
        FADE("تلاشي"),
        SLIDE("انزلاق جانبي"),
        SLIDE_UP("انزلاق من تحت"),
        ZOOM("تكبير"),
    }

    @Volatile private var guildsOn = true
    @Volatile private var channelsOn = true
    @Volatile private var guildStyle = Style.SLIDE
    @Volatile private var channelStyle = Style.FADE
    @Volatile private var durationMs = 250L

    private var lastGuildId = 0L
    private var lastChannelId = 0L

    init {
        settingsTab = SettingsTab(Sheet::class.java, SettingsTab.Type.BOTTOM_SHEET).withArgs(this)
    }

    override fun start(context: Context) {
        guildsOn = settings.getBool(KEY_GUILDS_ON, true)
        channelsOn = settings.getBool(KEY_CHANNELS_ON, true)
        guildStyle = styleOf(settings.getString(KEY_GUILD_STYLE, Style.SLIDE.name), Style.SLIDE)
        channelStyle = styleOf(settings.getString(KEY_CHANNEL_STYLE, Style.FADE.name), Style.FADE)
        durationMs = settings.getString(KEY_DURATION, "250").toLongOrNull() ?: 250L

        // Chat area: the model carries the id of the channel that is now shown
        patcher.after<WidgetChatList>(
            "configureUI",
            WidgetChatListModel::class.java,
        ) { param ->
            try {
                val id = (param.args[0] as WidgetChatListModel).channelId
                if (lastChannelId != 0L && id != lastChannelId && channelsOn) {
                    this.view?.let { animate(it, channelStyle) }
                }
                lastChannelId = id
            } catch (e: Throwable) {
                logger.error("Channel animation failed", e)
            }
        }

        // Channel list on the left: animates when you move to another server
        patcher.after<WidgetChannelsList>(
            "configureUI",
            WidgetChannelListModel::class.java,
        ) { param ->
            try {
                val id = (param.args[0] as WidgetChannelListModel).selectedGuild?.id ?: return@after
                if (lastGuildId != 0L && id != lastGuildId && guildsOn) {
                    this.view?.let { animate(it, guildStyle) }
                }
                lastGuildId = id
            } catch (e: Throwable) {
                logger.error("Server animation failed", e)
            }
        }
    }

    override fun stop(context: Context) {
        patcher.unpatchAll()
    }

    private fun styleOf(name: String, fallback: Style) =
        Style.values().firstOrNull { it.name == name } ?: fallback

    private fun animate(view: View, style: Style) {
        view.animate().cancel()
        view.alpha = 0f
        view.translationX = 0f
        view.translationY = 0f
        view.scaleX = 1f
        view.scaleY = 1f
        when (style) {
            Style.FADE -> Unit
            Style.SLIDE -> view.translationX = 40.dp.toFloat()
            Style.SLIDE_UP -> view.translationY = 60.dp.toFloat()
            Style.ZOOM -> {
                view.scaleX = 0.92f
                view.scaleY = 0.92f
            }
        }
        view.animate()
            .alpha(1f)
            .translationX(0f)
            .translationY(0f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(durationMs)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction {
                // Always leave the view exactly as it was
                view.alpha = 1f
                view.translationX = 0f
                view.translationY = 0f
                view.scaleX = 1f
                view.scaleY = 1f
            }
            .start()
    }

    class Sheet(private val plugin: BetterAnimations) : BottomSheet() {
        override fun onViewCreated(view: View, bundle: Bundle?) {
            super.onViewCreated(view, bundle)
            val context = requireContext()

            switch("أنميشن تبديل السيرفرات", plugin.guildsOn) {
                plugin.guildsOn = it
                plugin.settings.setBool(KEY_GUILDS_ON, it)
            }
            cycle("شكل أنميشن السيرفرات: ", { plugin.guildStyle.label }) {
                plugin.guildStyle = Style.values()[(plugin.guildStyle.ordinal + 1) % Style.values().size]
                plugin.settings.setString(KEY_GUILD_STYLE, plugin.guildStyle.name)
            }

            switch("أنميشن تبديل القنوات", plugin.channelsOn) {
                plugin.channelsOn = it
                plugin.settings.setBool(KEY_CHANNELS_ON, it)
            }
            cycle("شكل أنميشن القنوات: ", { plugin.channelStyle.label }) {
                plugin.channelStyle = Style.values()[(plugin.channelStyle.ordinal + 1) % Style.values().size]
                plugin.settings.setString(KEY_CHANNEL_STYLE, plugin.channelStyle.name)
            }

            cycle("السرعة: ", { "${plugin.durationMs} ms" }) {
                val options = listOf(150L, 250L, 400L, 600L)
                val next = options[(options.indexOf(plugin.durationMs) + 1) % options.size]
                plugin.durationMs = next
                plugin.settings.setString(KEY_DURATION, next.toString())
            }

            TextView(context).apply {
                text = "اضغط على الخيار عشان يتغير للي بعده. يتطبق عند تبديل السيرفر أو القناة."
                setPadding(16.dp, 8.dp, 16.dp, 16.dp)
                addView(this)
            }
        }

        private fun switch(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
            val item = Utils.createCheckedSetting(requireContext(), CheckedSetting.ViewType.SWITCH, title, null)
            item.isChecked = checked
            item.setOnCheckedListener { onChange(it) }
            addView(item)
        }

        private fun cycle(prefix: String, current: () -> String, onClick: () -> Unit) {
            TextView(requireContext()).apply {
                text = prefix + current()
                setPadding(16.dp, 12.dp, 16.dp, 12.dp)
                setOnClickListener {
                    onClick()
                    text = prefix + current()
                }
                addView(this)
            }
        }
    }

    private companion object {
        const val KEY_GUILDS_ON = "guildsOn"
        const val KEY_CHANNELS_ON = "channelsOn"
        const val KEY_GUILD_STYLE = "guildStyle"
        const val KEY_CHANNEL_STYLE = "channelStyle"
        const val KEY_DURATION = "duration"
    }
}
