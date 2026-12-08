package com.github.yournamehere

import android.content.Context
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.aliucord.Utils
import com.aliucord.annotations.AliucordPlugin
import com.aliucord.entities.Plugin
import com.aliucord.patcher.after
import com.aliucord.utils.DimenUtils.dp
import com.aliucord.widgets.BottomSheet
import com.discord.views.CheckedSetting
import com.discord.widgets.channels.list.WidgetChannelsListAdapter
import com.discord.widgets.channels.list.items.ChannelListItem
import java.util.WeakHashMap

@AliucordPlugin(requiresRestart = false)
@Suppress("unused")
class CompactVoiceList : Plugin() {
    @Volatile
    private var enabled = true

    // Original values of every view we touched, so turning the plugin off puts them back
    private class Original(
        val width: Int,
        val height: Int,
        val textSizePx: Float,
        val padding: IntArray,
        val minHeight: Int,
    )

    private val originals = WeakHashMap<View, Original>()

    init {
        settingsTab = SettingsTab(Sheet::class.java, SettingsTab.Type.BOTTOM_SHEET).withArgs(this)
    }

    override fun start(context: Context) {
        enabled = settings.getBool(KEY_ENABLED, true)

        patcher.after<WidgetChannelsListAdapter.ItemVoiceUser>(
            "onConfigure",
            Int::class.javaPrimitiveType!!,
            ChannelListItem::class.java,
        ) { param ->
            try {
                val root = (param.thisObject as RecyclerView.ViewHolder).itemView
                if (enabled) compact(root) else restore(root)
            } catch (e: Throwable) {
                logger.error("CompactVoiceList failed", e)
            }
        }
    }

    override fun stop(context: Context) {
        patcher.unpatchAll()
    }

    private fun remember(v: View) {
        if (originals.containsKey(v)) return
        val lp = v.layoutParams
        originals[v] = Original(
            lp?.width ?: 0,
            lp?.height ?: 0,
            (v as? TextView)?.textSize ?: 0f,
            intArrayOf(v.paddingLeft, v.paddingTop, v.paddingRight, v.paddingBottom),
            v.minimumHeight,
        )
    }

    private fun compact(root: View) {
        walk(root) { v ->
            remember(v)
            val lp = v.layoutParams
            if (v === root) {
                v.minimumHeight = 0
                v.setPadding(v.paddingLeft, 1.dp, v.paddingRight, 1.dp)
                if (lp != null && lp.height > 0) {
                    lp.height = 28.dp
                    v.layoutParams = lp
                }
            } else if (v is ImageView && lp != null) {
                if (lp.width > 20.dp) lp.width = 20.dp
                if (lp.height > 20.dp) lp.height = 20.dp
                v.layoutParams = lp
            } else if (v is TextView) {
                v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            }
        }
    }

    private fun restore(root: View) {
        walk(root) { v ->
            val o = originals[v] ?: return@walk
            val lp = v.layoutParams
            if (lp != null) {
                lp.width = o.width
                lp.height = o.height
                v.layoutParams = lp
            }
            v.minimumHeight = o.minHeight
            v.setPadding(o.padding[0], o.padding[1], o.padding[2], o.padding[3])
            if (v is TextView) v.setTextSize(TypedValue.COMPLEX_UNIT_PX, o.textSizePx)
        }
    }

    private fun walk(v: View, action: (View) -> Unit) {
        action(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i), action)
    }

    class Sheet(private val plugin: CompactVoiceList) : BottomSheet() {
        override fun onViewCreated(view: View, bundle: Bundle?) {
            super.onViewCreated(view, bundle)
            val item = Utils.createCheckedSetting(requireContext(), CheckedSetting.ViewType.SWITCH, "قائمة صوتية مصغّرة", null)
            item.isChecked = plugin.enabled
            item.setOnCheckedListener { on ->
                plugin.enabled = on
                plugin.settings.setBool(KEY_ENABLED, on)
            }
            addView(item)
            TextView(requireContext()).apply {
                text = "يتطبق على الأعضاء تحت الرومات الصوتية في قائمة القنوات. اطلع وارجع لقائمة السيرفر عشان يتحدث."
                setPadding(16.dp, 8.dp, 16.dp, 16.dp)
                addView(this)
            }
        }
    }

    private companion object {
        const val KEY_ENABLED = "enabled"
    }
}
