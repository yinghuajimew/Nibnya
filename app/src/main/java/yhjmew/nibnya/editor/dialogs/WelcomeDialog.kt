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
 * ## 只弹一次
 * 由一个 prefs 开关控制（[KEY_SHOWN]）。用户点了「确定」才写，
 * 直接按返回/点外面关掉**不算看过** —— 那样下次还会再弹。
 * 这是有意的：如果用户没看清就划走了，等于没读到。
 * 但弹窗本身是 cancelable 的，不会把人锁在屏幕里。
 */
object WelcomeDialog {

    /** 已经弹过一次的标记。 */
    private const val KEY_SHOWN = "welcome_shown_v1"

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
