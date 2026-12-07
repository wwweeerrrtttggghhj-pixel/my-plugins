package com.github.yournamehere

import android.content.Context
import android.os.Bundle
import android.view.View
import android.widget.TextView
import com.aliucord.Utils
import com.aliucord.annotations.AliucordPlugin
import com.aliucord.entities.Plugin
import com.aliucord.patcher.before
import com.aliucord.utils.DimenUtils.dp
import com.aliucord.widgets.BottomSheet
import com.discord.stores.StoreGatewayConnection
import com.discord.views.CheckedSetting

@AliucordPlugin(requiresRestart = false)
@Suppress("unused")
class FakeDeafen : Plugin() {
    @Volatile
    private var enabled = false

    init {
        settingsTab = SettingsTab(Sheet::class.java, SettingsTab.Type.BOTTOM_SHEET).withArgs(this)
    }

    override fun start(context: Context) {
        enabled = settings.getBool(KEY_ENABLED, false)

        // StoreGatewayConnection.voiceStateUpdate(guildId, channelId, selfMute, selfDeaf, selfVideo, preferredRegion, ...)
        // is what tells the server your voice state. Only the selfDeaf flag (args[3]) is changed here.
        // Audio itself does not go through this call, so hearing and talking are unaffected.
        patcher.before<StoreGatewayConnection>(
            "voiceStateUpdate",
            java.lang.Long::class.java,
            java.lang.Long::class.java,
            java.lang.Boolean.TYPE,
            java.lang.Boolean.TYPE,
            java.lang.Boolean.TYPE,
            String::class.java,
            java.lang.Boolean.TYPE,
        ) { param ->
            try {
                if (enabled) param.args[3] = true
            } catch (e: Throwable) {
                logger.error("FakeDeafen failed, sending original state", e)
            }
        }
    }

    override fun stop(context: Context) {
        patcher.unpatchAll()
    }

    class Sheet(private val plugin: FakeDeafen) : BottomSheet() {
        override fun onViewCreated(view: View, bundle: Bundle?) {
            super.onViewCreated(view, bundle)
            val context = requireContext()

            val item = Utils.createCheckedSetting(context, CheckedSetting.ViewType.SWITCH, "ديفن وهمي", null)
            item.isChecked = plugin.enabled
            item.setOnCheckedListener { on ->
                plugin.enabled = on
                plugin.settings.setBool(KEY_ENABLED, on)
            }
            addView(item)

            TextView(context).apply {
                text = "يتطبق بعد ما تغيّر حالتك في الروم: اضغط ميوت مرتين (أو اطلع وادخل). تسمع وتتكلم عادي، والناس بس يشوفون أيقونة الديفن."
                setPadding(16.dp, 8.dp, 16.dp, 16.dp)
                addView(this)
            }
        }
    }

    private companion object {
        const val KEY_ENABLED = "enabled"
    }
}
