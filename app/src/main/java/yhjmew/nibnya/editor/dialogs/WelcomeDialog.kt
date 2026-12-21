package yhjmew.nibnya.editor.dialogs

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.Html
import android.text.method.LinkMovementMethod
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import yhjmew.nibnya.R
import yhjmew.nibnya.util.AppFont
import yhjmew.nibnya.util.FontAlertDialog

/**
 * 首次启动的说明弹窗（2026-12-21）。
 *
 * 用户原话：
 * 「第一次使用这个软件的时候，有一个弹窗说明当前的这个软件。
 *   先说明为什么这次发的版本都被拖了，好像快要有三个月了，
 *   以及目前的情况就是还会再接着补充更多的拓展功能，
 *   然后再贴出对应的 QQ 群链接以及我的 B 站空间链接，
 *   还有就是 GitHub 的仓库链接，Discord 和 telegram 连接。
 *   然后有一个确定点击就可以关闭」。
 *
 * ## 为什么单独写而不是塞进「关于」
 * 「关于」是给已经用起来的人查资料的，可以随时点开；
 * 这一个只在**第一次**出现，语气得是"跟你说一声"，不是"资料页"。
 * 而且它要能滚 —— 链接列表加上说明文字肯定超过一屏。
 *
 * ## 只弹一次 —— 按「这一版公告」算，不是按「这个应用」算
 *
 * 用户原话：「如果你之前装过软件，但是你这回装了新版本有了弹窗公告之后，
 * 也就是第一次启动的时候会展示嘛，但是它不会显示，所以说只能给展示。
 * 第一次安装使用的用户不会在第二次安装的用户已经使用过的展示，
 * 这个需要解决一下」。
 *
 * 旧做法是一个固定的布尔开关 `welcome_shown_v1`：老用户早在上一版
 * 装过、点过一次「确定」，这个键就是 true —— 之后**任何**新公告都
 * 不会再弹，等于这个功能对老用户彻底失效。
 *
 * 现在把键名和**公告版本**绑定：公告内容一改，KEY 就跟着改，
 * 所有用户（新装 / 老用户）都会在升级后看到它一次；
 * 而同一版公告仍然只弹一次，老用户不会每次启动都被骚扰。
 *
 * ## 改公告时要做的事
 * 更新 ANNOUNCEMENT_VERSION，同时改 welcome_body 的文案。
 * 忘了改版本号 = 这次公告不会推送给已经看过上一版的用户。
 */
object WelcomeDialog {

    /**
     * 当前这版公告的标识。
     *
     * 🔁 **每次改 welcome_body 都要把它一起改掉**，否则老用户看不到新公告。
     * 建议直接用发布的版本号。
     */
    private const val ANNOUNCEMENT_VERSION = "1.0.5a"

    /** 已经看过**这一版**公告的标记。键名带版本，换版本 = 重新弹。 */
    private const val KEY_SHOWN = "welcome_shown_" + ANNOUNCEMENT_VERSION

    /** 是否需要展示（还没看过）。 */
    fun shouldShow(ctx: Context): Boolean = try {
        !ctx.getSharedPreferences("nbt_config", Context.MODE_PRIVATE)
            .getBoolean(KEY_SHOWN, false)
    } catch (_: Throwable) {
        false
    }

    private fun markShown(ctx: Context) {
        try {
            ctx.getSharedPreferences("nbt_config", Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_SHOWN, true).apply()
        } catch (_: Throwable) {
        }
    }

    /**
     * 展示弹窗。
     *
     * @param onDismiss 关闭后的回调（用于恢复界面状态）
     */
    fun show(ctx: Context, onDismiss: (() -> Unit)? = null) {
        val density = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(4), dp(20), dp(4))
        }

        /*
         * 内容用一个能滚的 TextView，而不是 AlertDialog.setMessage。
         *
         * 原因：setMessage 的点击链接、字号、行距都由系统主题决定，
         * 第三方主题下会变成蓝色下划线链接 + 小字号，和整个应用的
         * 观感对不上。自己建一个，套 AppFont，链接色用主题强调色。
         */
        val body = TextView(ctx).apply {
            textSize = 13.5f
            setLineSpacing(dp(4).toFloat(), 1f)
            movementMethod = LinkMovementMethod.getInstance()
            setLinkTextColor(
                (ctx as? yhjmew.nibnya.MainActivity)?.let {
                    androidx.core.content.ContextCompat.getColor(ctx, R.color.c_link_lang)
                } ?: if (android.os.Build.VERSION.SDK_INT >= 23) {
                    ctx.getColor(R.color.c_link_lang)
                } else {
                    0xFF2196F3.toInt()
                }
            )
            setTextColor(
                if (android.os.Build.VERSION.SDK_INT >= 23) {
                    ctx.getColor(R.color.app_text_primary)
                } else {
                    0xFF222222.toInt()
                }
            )
            AppFont.apply(this)
            text = Html.fromHtml(ctx.getString(R.string.welcome_body), Html.FROM_HTML_MODE_LEGACY)
        }
        root.addView(body, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ))

        // 版本号单独一行，弱化显示
        root.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.welcome_version, versionName(ctx))
            textSize = 11.5f
            gravity = Gravity.END
            setTextColor(
                if (android.os.Build.VERSION.SDK_INT >= 23) {
                    ctx.getColor(R.color.app_text_tertiary)
                } else {
                    0xFF999999.toInt()
                }
            )
            setPadding(0, dp(10), 0, 0)
            AppFont.apply(this)
        })

        FontAlertDialog.DlgBuilder(ctx)
            .setTitle(ctx.getString(R.string.welcome_title))
            .setView(root)
            .setPositiveButton(ctx.getString(R.string.btn_ok)) { _, _ ->
                markShown(ctx)
                onDismiss?.invoke()
            }
            .setOnCancelListener {
                // 直接关掉不算看过
                onDismiss?.invoke()
            }
            .show()
    }

    /** 从 PackageManager 取版本名；取不到就空串。 */
    private fun versionName(ctx: Context): String = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: ""
    } catch (_: Throwable) {
        ""
    }

    /** 打开一个链接。链接写死在 strings.xml 里，这里只负责跳。 */
    fun openUrl(ctx: Context, url: String) {
        try {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Throwable) {
        }
    }
}
