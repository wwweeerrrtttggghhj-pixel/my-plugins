package com.github.yournamehere

import android.app.AlertDialog
import android.content.Context
import android.os.Bundle
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.BounceInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.Interpolator
import android.view.animation.OvershootInterpolator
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
import com.discord.widgets.user.usersheet.WidgetUserSheet
import com.discord.widgets.user.usersheet.WidgetUserSheetViewModel
import java.util.Collections
import java.util.WeakHashMap
import kotlin.random.Random

@AliucordPlugin(requiresRestart = false)
@Suppress("unused")
class BetterAnimations : Plugin() {
    enum class Style(val label: String) {
        FADE("تلاشي"),
        SLIDE_RIGHT("انزلاق من اليمين"),
        SLIDE_LEFT("انزلاق من اليسار"),
        SLIDE_UP("انزلاق من تحت"),
        SLIDE_DOWN("انزلاق من فوق"),
        ZOOM_IN("تكبير"),
        ZOOM_OUT("تصغير"),
        FLIP("قلب"),
        ROTATE("دوران خفيف"),
        BOUNCE("ارتداد"),
        ELASTIC("مرونة"),
        RANDOM("عشوائي"),
    }

    enum class Easing(val label: String) {
        SMOOTH("ناعم"),
        SPRING("نابض"),
        BOUNCE("ارتداد"),
        EASE("بداية ونهاية هادئة"),
    }

    // One animated place in the app: on/off switch and its own style
    class Target(val key: String, val title: String, defaultStyle: Style, val defaultOn: Boolean = true) {
        @Volatile var on = defaultOn
        @Volatile var style = defaultStyle
        val defaultName = defaultStyle.name
    }

    val guilds = Target("guilds", "تبديل السيرفرات", Style.SLIDE_RIGHT)
    val channels = Target("channels", "تبديل القنوات", Style.FADE)
    val profile = Target("profile", "فتح البروفايل", Style.SLIDE_UP)
    val sheets = Target("sheets", "القوائم السفلية والنوافذ", Style.ZOOM_IN)
    val settingsPages = Target("settingsPages", "صفحات الإعدادات", Style.SLIDE_RIGHT)
    val otherScreens = Target("otherScreens", "باقي الشاشات (تجريبي)", Style.FADE, defaultOn = false)
    val targets = listOf(guilds, channels, profile, sheets, settingsPages, otherScreens)

    @Volatile var easing = Easing.SMOOTH
    @Volatile var durationMs = 300L

    private var lastGuildId = 0L
    private var lastChannelId = 0L
    private val animatedSheets = Collections.newSetFromMap(WeakHashMap<Any, Boolean>())

    init {
        settingsTab = SettingsTab(Sheet::class.java, SettingsTab.Type.BOTTOM_SHEET).withArgs(this)
    }

    override fun start(context: Context) {
        for (t in targets) {
            t.on = settings.getBool("${t.key}_on", t.defaultOn)
            t.style = Style.values().firstOrNull { it.name == settings.getString("${t.key}_style", t.defaultName) }
                ?: Style.valueOf(t.defaultName)
        }
        easing = Easing.values().firstOrNull { it.name == settings.getString(KEY_EASING, Easing.SMOOTH.name) } ?: Easing.SMOOTH
        durationMs = settings.getString(KEY_DURATION, "300").toLongOrNull() ?: 300L

        patcher.after<WidgetChatList>("configureUI", WidgetChatListModel::class.java) { param ->
            try {
                val id = (param.args[0] as WidgetChatListModel).channelId
                if (lastChannelId != 0L && id != lastChannelId && channels.on) {
                    this.view?.let { animate(it, channels.style) }
                }
                lastChannelId = id
            } catch (e: Throwable) {
                logger.error("Channel animation failed", e)
            }
        }

        patcher.after<WidgetChannelsList>("configureUI", WidgetChannelListModel::class.java) { param ->
            try {
                val id = (param.args[0] as WidgetChannelListModel).selectedGuild?.id ?: return@after
                if (lastGuildId != 0L && id != lastGuildId && guilds.on) {
                    this.view?.let { animate(it, guilds.style) }
                }
                lastGuildId = id
            } catch (e: Throwable) {
                logger.error("Server animation failed", e)
            }
        }

        hookFragments()

        // The profile sheet redraws many times while it loads, so each sheet is animated only once
        patcher.after<WidgetUserSheet>("configureUI", WidgetUserSheetViewModel.ViewState::class.java) { _ ->
            try {
                if (!profile.on || !animatedSheets.add(this)) return@after
                val root = WidgetUserSheet.`access$getBinding$p`(this).root
                animate(root, profile.style)
            } catch (e: Throwable) {
                logger.error("Profile animation failed", e)
            }
        }
    }

    // Every screen, sheet and dialog goes through Fragment.onViewCreated, so one hook covers them all.
    // The ones handled above are skipped, and each fragment is animated only once.
    private fun hookFragments() {
        patcher.after<Fragment>("onViewCreated", View::class.java, Bundle::class.java) { param ->
            try {
                val v = param.args[0] as View
                val name = this.javaClass.name
                if (this is WidgetChatList || this is WidgetChannelsList || this is WidgetUserSheet) return@after
                if (!animatedSheets.add(this)) return@after

                val target = when {
                    this is DialogFragment -> sheets
                    name.startsWith("com.discord.widgets.settings") || name.startsWith("com.aliucord") -> settingsPages
                    else -> otherScreens
                }
                if (target.on) animate(v, target.style)
            } catch (e: Throwable) {
                logger.error("Screen animation failed", e)
            }
        }
    }

    override fun stop(context: Context) {
        patcher.unpatchAll()
    }

    private fun interpolator(style: Style): Interpolator = when (style) {
        Style.BOUNCE -> BounceInterpolator()
        Style.ELASTIC -> OvershootInterpolator(2.2f)
        else -> when (easing) {
            Easing.SMOOTH -> DecelerateInterpolator()
            Easing.SPRING -> OvershootInterpolator(1.4f)
            Easing.BOUNCE -> BounceInterpolator()
            Easing.EASE -> AccelerateDecelerateInterpolator()
        }
    }

    private fun animate(view: View, requested: Style) {
        val style = if (requested == Style.RANDOM) {
            val options = Style.values().filter { it != Style.RANDOM }
            options[Random.nextInt(options.size)]
        } else {
            requested
        }

        view.animate().cancel()
        reset(view)
        view.alpha = 0f
        when (style) {
            Style.SLIDE_RIGHT -> view.translationX = 48.dp.toFloat()
            Style.SLIDE_LEFT -> view.translationX = (-48).dp.toFloat()
            Style.SLIDE_UP, Style.BOUNCE -> view.translationY = 64.dp.toFloat()
            Style.SLIDE_DOWN -> view.translationY = (-64).dp.toFloat()
            Style.ZOOM_IN -> {
                view.scaleX = 0.88f
                view.scaleY = 0.88f
            }
            Style.ZOOM_OUT -> {
                view.scaleX = 1.12f
                view.scaleY = 1.12f
            }
            Style.FLIP -> {
                view.cameraDistance = 8000f * view.resources.displayMetrics.density
                view.rotationY = 70f
            }
            Style.ROTATE -> view.rotation = -6f
            Style.ELASTIC -> {
                view.scaleX = 0.7f
                view.scaleY = 0.7f
            }
            else -> {}
        }

        view.animate()
            .alpha(1f)
            .translationX(0f)
            .translationY(0f)
            .scaleX(1f)
            .scaleY(1f)
            .rotation(0f)
            .rotationY(0f)
            .setDuration(durationMs)
            .setInterpolator(interpolator(style))
            .withEndAction { reset(view) }
            .start()
    }

    // Always leaves the view exactly as the app expects it
    private fun reset(view: View) {
        view.alpha = 1f
        view.translationX = 0f
        view.translationY = 0f
        view.scaleX = 1f
        view.scaleY = 1f
        view.rotation = 0f
        view.rotationY = 0f
    }

    class Sheet(private val plugin: BetterAnimations) : BottomSheet() {
        override fun onViewCreated(view: View, bundle: Bundle?) {
            super.onViewCreated(view, bundle)
            val context = requireContext()

            for (t in plugin.targets) {
                switch(t.title, t.on) {
                    t.on = it
                    plugin.settings.setBool("${t.key}_on", it)
                }
                picker("الشكل", { t.style.label }, Style.values().map { it.label }) { index ->
                    t.style = Style.values()[index]
                    plugin.settings.setString("${t.key}_style", t.style.name)
                }
            }

            picker("الحركة", { plugin.easing.label }, Easing.values().map { it.label }) { index ->
                plugin.easing = Easing.values()[index]
                plugin.settings.setString(KEY_EASING, plugin.easing.name)
            }

            val speeds = listOf(150L, 300L, 500L, 800L)
            picker("السرعة", { "${plugin.durationMs} ms" }, speeds.map { "$it ms" }) { index ->
                plugin.durationMs = speeds[index]
                plugin.settings.setString(KEY_DURATION, speeds[index].toString())
            }

            TextView(context).apply {
                text = "اضغط على أي خيار تختار منه. \"باقي الشاشات\" تجريبي ومطفي افتراضياً، فعّله إذا تبي الحركة على كل شاشة."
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

        private fun picker(title: String, current: () -> String, options: List<String>, onPick: (Int) -> Unit) {
            val ctx = requireContext()
            TextView(ctx).apply {
                text = "$title: ${current()}"
                setPadding(32.dp, 10.dp, 16.dp, 10.dp)
                setOnClickListener {
                    AlertDialog.Builder(ctx)
                        .setTitle(title)
                        .setItems(options.toTypedArray()) { _, which ->
                            onPick(which)
                            text = "$title: ${current()}"
                        }
                        .show()
                }
                addView(this)
            }
        }
    }

    private companion object {
        const val KEY_EASING = "easing"
        const val KEY_DURATION = "duration"
    }
}
