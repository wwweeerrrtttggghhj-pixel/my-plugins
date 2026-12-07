package com.github.yournamehere

import android.content.Context
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.ClickableSpan
import android.view.View
import android.widget.TextView
import com.aliucord.Utils
import com.aliucord.annotations.AliucordPlugin
import com.aliucord.entities.Plugin
import com.aliucord.fragments.SettingsPage
import com.aliucord.utils.DimenUtils.dp
import com.aliucord.utils.RxUtils.subscribe
import com.aliucord.wrappers.GuildRoleWrapper.Companion.name
import com.discord.models.member.GuildMember
import com.discord.stores.StoreStream
import com.discord.utilities.rest.RestAPI
import com.discord.utilities.rx.ObservableExtensionsKt
import com.discord.utilities.textprocessing.node.RoleMentionNode
import com.discord.widgets.user.usersheet.WidgetUserSheet
import com.lytefast.flexinput.R
import de.robv.android.xposed.XC_MethodHook

@AliucordPlugin(requiresRestart = false)
@Suppress("unused")
class RoleMentionMembers : Plugin() {
    private val startLength = ThreadLocal<Int>()

    override fun start(context: Context) {
        // Same method that the RoleContextMenu plugin patches. This one only adds a click span after
        // the original rendering, so the look of the mention does not change.
        patcher.patch(
            RoleMentionNode::class.java.getDeclaredMethod(
                "render",
                SpannableStringBuilder::class.java,
                RoleMentionNode.RenderContext::class.java,
            ),
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    startLength.set((param.args[0] as SpannableStringBuilder).length)
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    try {
                        val builder = param.args[0] as SpannableStringBuilder
                        val start = startLength.get() ?: return
                        if (builder.length <= start) return

                        val roleId = param.thisObject.javaClass.getMethod("getRoleId").invoke(param.thisObject) as Long
                        val renderContext = param.args[1] as RoleMentionNode.RenderContext
                        val roleName = renderContext.roles?.get(roleId)?.name ?: "role"

                        builder.setSpan(
                            object : ClickableSpan() {
                                override fun onClick(widget: View) {
                                    open(widget.context, roleName, roleId)
                                }

                                // Keep the colors and style of the original mention
                                override fun updateDrawState(ds: TextPaint) {}
                            },
                            start,
                            builder.length,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                        )
                    } catch (e: Throwable) {
                        logger.error("Failed to add role click", e)
                    }
                }
            },
        )
    }

    override fun stop(context: Context) {
        patcher.unpatchAll()
    }

    private fun open(context: Context, roleName: String, roleId: Long) {
        try {
            val guildId = StoreStream.getGuildSelected().selectedGuildId
            Utils.openPageWithProxy(context, MembersPage(roleName, guildId, roleId))
        } catch (e: Throwable) {
            logger.errorToast("تعذر فتح قائمة الأعضاء", e)
        }
    }

    class MembersPage(
        private val roleName: String,
        private val guildId: Long,
        private val roleId: Long,
    ) : SettingsPage() {
        override fun onViewBound(view: View) {
            super.onViewBound(view)
            setActionBarTitle("أعضاء الرول")
            setActionBarSubtitle(roleName)

            val context = requireContext()
            val status = TextView(context, null, 0, R.i.UiKit_Settings_Item_Header).apply {
                text = "جاري التحميل..."
                addView(this)
            }

            ObservableExtensionsKt.computationLatest(
                RestAPI.getApi().getGuildRoleMemberIds(guildId, roleId),
            ).subscribe {
                val ids: List<Long> = this
                try {
                    val missing = ids.filter { it !in StoreStream.getUsers().users.keys }
                    if (missing.isNotEmpty()) StoreStream.getUsers().fetchUsers(missing)
                } catch (e: Throwable) {
                    // Names that are not cached yet are shown as ids below
                }
                Utils.mainThread.post { show(status, ids) }
            }
        }

        private fun show(status: TextView, ids: List<Long>) {
            try {
                status.text = "$roleName • ${ids.size}"
                if (ids.isEmpty()) {
                    status.text = "ما فيه أعضاء بهذا الرول، أو ما قدرت أجلبهم."
                    return
                }

                val context = requireContext()
                val users = StoreStream.getUsers().getUsers(ids, true)

                val entries = ids.map { id ->
                    val user = users[id]
                    val member = StoreStream.getGuilds().getMember(guildId, id)
                    val name = if (user == null) "مستخدم $id" else GuildMember.getNickOrUsername(member, user)
                    id to name
                }.sortedBy { it.second.lowercase() }

                for ((id, name) in entries.take(MAX_SHOWN)) {
                    TextView(context, null, 0, R.i.UiKit_Settings_Item).apply {
                        text = name
                        setPadding(16.dp, 12.dp, 16.dp, 12.dp)
                        setOnClickListener {
                            try {
                                WidgetUserSheet.Companion.`show$default`(
                                    WidgetUserSheet.Companion,
                                    id,
                                    0L,
                                    parentFragmentManager,
                                    guildId,
                                    null,
                                    null,
                                    null,
                                    112,
                                    null,
                                )
                            } catch (e: Throwable) {
                                // Profile could not be opened
                            }
                        }
                        addView(this)
                    }
                }

                if (entries.size > MAX_SHOWN) {
                    TextView(context, null, 0, R.i.UiKit_Settings_Item_Header).apply {
                        text = "+${entries.size - MAX_SHOWN} آخرين"
                        addView(this)
                    }
                }
            } catch (e: Throwable) {
                status.text = "حدث خطأ أثناء عرض الأعضاء"
            }
        }
    }

    private companion object {
        const val MAX_SHOWN = 300
    }
}
