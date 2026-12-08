package com.github.yournamehere

import android.content.Context
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.aliucord.Http
import com.aliucord.Utils
import com.aliucord.annotations.AliucordPlugin
import com.aliucord.entities.Plugin
import com.aliucord.patcher.after
import com.aliucord.utils.DimenUtils.dp
import com.discord.widgets.user.usersheet.WidgetUserSheet
import com.discord.widgets.user.usersheet.WidgetUserSheetViewModel
import com.facebook.drawee.view.SimpleDraweeView
import java.util.concurrent.ConcurrentHashMap

@AliucordPlugin(requiresRestart = false)
@Suppress("unused")
class ProfileBadges : Plugin() {
    private class Badge(val description: String, val icon: String)

    // userId -> badges, so reopening a profile is instant and we do not repeat requests
    private val cache = ConcurrentHashMap<Long, List<Badge>>()
    private val loading = ConcurrentHashMap.newKeySet<Long>()

    override fun start(context: Context) {
        patcher.after<WidgetUserSheet>(
            "configureUI",
            WidgetUserSheetViewModel.ViewState::class.java,
        ) { param ->
            try {
                val viewState = param.args[0] as? WidgetUserSheetViewModel.ViewState.Loaded ?: return@after
                bind(WidgetUserSheet.`access$getBinding$p`(this).root, viewState.user.id)
            } catch (e: Throwable) {
                logger.error("ProfileBadges failed", e)
            }
        }
    }

    override fun stop(context: Context) {
        patcher.unpatchAll()
    }

    private fun bind(root: View, userId: Long) {
        val content = root.findViewById<LinearLayout>(Utils.getResId("user_sheet_content", "id")) ?: return
        var card = content.findViewById<LinearLayout>(CARD_ID)
        if (card == null) {
            val context = content.context
            card = LinearLayout(context).apply {
                id = CARD_ID
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
                setBackgroundColor(0x1A808080)
                setPadding(16.dp, 12.dp, 16.dp, 12.dp)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { setMargins(12.dp, 8.dp, 12.dp, 8.dp) }
            }
            val about = content.findViewById<View>(Utils.getResId("about_me_card", "id"))
            val index = if (about != null && about.parent === content) content.indexOfChild(about) else -1
            if (index >= 0) content.addView(card, index) else content.addView(card)
        }

        // The sheet can be reused for another user, so remember who the card currently belongs to
        card.tag = userId
        val cached = cache[userId]
        if (cached != null) {
            render(card, cached)
        } else {
            card.visibility = View.GONE
            fetch(card, userId)
        }
    }

    private fun fetch(card: LinearLayout, userId: Long) {
        if (!loading.add(userId)) return
        Thread {
            try {
                val data = Http.Request
                    .newDiscordRequest("https://discord.com/api/v9/users/$userId/profile?with_mutual_guilds=false")
                    .execute()
                    .json(Map::class.java)

                val list = (data["badges"] as? List<*>)?.mapNotNull { item ->
                    val map = item as? Map<*, *> ?: return@mapNotNull null
                    val icon = map["icon"] as? String ?: return@mapNotNull null
                    Badge(map["description"] as? String ?: "", icon)
                } ?: emptyList()

                cache[userId] = list
                Utils.mainThread.post {
                    if (card.tag == userId) render(card, list)
                }
            } catch (e: Throwable) {
                logger.error("Failed to load badges for $userId", e)
            } finally {
                loading.remove(userId)
            }
        }.start()
    }

    private fun render(card: LinearLayout, badges: List<Badge>) {
        card.removeAllViews()
        if (badges.isEmpty()) {
            card.visibility = View.GONE
            return
        }
        val context = card.context

        TextView(context).apply {
            text = "الشارات (${badges.size})"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, 0, 0, 8.dp)
            card.addView(this)
        }

        // Rows of 6 badges, since a plain LinearLayout does not wrap
        for (chunk in badges.chunked(PER_ROW)) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.START
            }
            for (badge in chunk) {
                SimpleDraweeView(context).apply {
                    layoutParams = LinearLayout.LayoutParams(40.dp, 40.dp).apply { setMargins(0, 0, 8.dp, 8.dp) }
                    setImageURI("https://cdn.discordapp.com/badge-icons/${badge.icon}.png")
                    setOnClickListener {
                        if (badge.description.isNotEmpty()) Utils.showToast(badge.description)
                    }
                    row.addView(this)
                }
            }
            card.addView(row)
        }
        card.visibility = View.VISIBLE
    }

    private companion object {
        const val PER_ROW = 6
        val CARD_ID = View.generateViewId()
    }
}
