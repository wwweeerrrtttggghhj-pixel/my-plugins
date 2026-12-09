package com.github.yournamehere

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.aliucord.Utils
import com.aliucord.annotations.AliucordPlugin
import com.aliucord.api.CommandsAPI.CommandResult
import com.aliucord.entities.Plugin
import com.aliucord.patcher.after
import com.aliucord.utils.DimenUtils.dp
import com.aliucord.utils.RxUtils.await
import com.aliucord.wrappers.ChannelWrapper
import com.discord.stores.StoreStream
import com.discord.utilities.rest.RestAPI
import com.discord.widgets.channels.list.WidgetChannelsListItemChannelActions
import com.lytefast.flexinput.R

@AliucordPlugin(requiresRestart = false)
@Suppress("unused")
class ReadAllNotifications : Plugin() {
    @Volatile
    private var running = false

    override fun start(context: Context) {
        commands.registerCommand("readall", "Mark every server and DM as read") {
            readAll()
            CommandResult("جاري تعليم كل السيرفرات والرسائل الخاصة كمقروءة...", null, false)
        }

        // Adds an entry to the menu that opens when you long-press a channel
        patcher.after<WidgetChannelsListItemChannelActions>(
            "configureUI",
            WidgetChannelsListItemChannelActions.Model::class.java,
        ) { _ ->
            try {
                val root = this.view as? ViewGroup ?: return@after
                if (root.findViewWithTag<View>(TAG_BUTTON) != null) return@after
                val container = findVerticalContainer(root) ?: return@after

                // Put it right before the app's own "Mark As Read" entry when there is one
                var index = container.childCount
                for (i in 0 until container.childCount) {
                    val v = container.getChildAt(i)
                    if (v is TextView && v.text.toString().contains("Mark As Read", ignoreCase = true)) {
                        index = i
                        break
                    }
                }

                val item = TextView(root.context, null, 0, R.i.UiKit_Settings_Item).apply {
                    tag = TAG_BUTTON
                    text = "تعليم كل الإشعارات كمقروءة"
                    setPadding(16.dp, 14.dp, 16.dp, 14.dp)
                    setOnClickListener {
                        this@after.dismiss()
                        readAll()
                    }
                }
                container.addView(item, index)
            } catch (e: Throwable) {
                logger.error("Failed to add read-all entry", e)
            }
        }
    }

    override fun stop(context: Context) {
        patcher.unpatchAll()
        commands.unregisterAll()
    }

    private fun findVerticalContainer(v: View): LinearLayout? {
        if (v is LinearLayout && v.orientation == LinearLayout.VERTICAL && v.childCount > 1) return v
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) findVerticalContainer(v.getChildAt(i))?.let { return it }
        }
        return null
    }

    private fun readAll() {
        if (running) {
            Utils.showToast("جاري التعليم، انتظر شوي")
            return
        }
        running = true
        Utils.showToast("جاري تعليم الكل كمقروء...")

        Thread {
            var servers = 0
            var dms = 0
            try {
                val readStates = StoreStream.getReadStates()
                val unreadGuilds: Set<Long> = readStates.unreadGuildIds.await().first ?: emptySet()
                val unreadChannels: Set<Long> = readStates.unreadChannelIds.await().first ?: emptySet()

                // Servers: one request per server with unread messages, spaced out to avoid rate limits
                for (guildId in unreadGuilds) {
                    val (_, err) = RestAPI.api.ackGuild(guildId).await()
                    if (err != null) logger.error("Failed to mark server $guildId as read", err) else servers++
                    Thread.sleep(350)
                }

                // Direct messages and groups have no server, so they are marked one by one
                for (channelId in unreadChannels) {
                    val channel = StoreStream.getChannels().getChannel(channelId) ?: continue
                    if (ChannelWrapper(channel).guildId != 0L) continue
                    StoreStream.getMessageAck().ack(channelId, false, false)
                    dms++
                }

                Utils.mainThread.post {
                    Utils.showToast("تم: $servers سيرفر و $dms محادثة خاصة")
                }
            } catch (e: Throwable) {
                logger.error("Read-all failed", e)
                Utils.mainThread.post { Utils.showToast("صار خطأ أثناء التعليم، جرب مرة ثانية") }
            } finally {
                running = false
            }
        }.start()
    }

    private companion object {
        const val TAG_BUTTON = "read_all_button"
    }
}
