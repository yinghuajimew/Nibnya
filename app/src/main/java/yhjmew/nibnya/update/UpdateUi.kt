package yhjmew.nibnya.update

import android.app.ProgressDialog
import android.content.Context
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import yhjmew.nibnya.R
import yhjmew.nibnya.util.AppFont
import yhjmew.nibnya.util.FontAlertDialog

/**
 * 更新相关的界面（2026-12-21）。
 *
 * 只做三件事：检查 → 选源下载 → 拉起安装器。
 * 不做强制更新 —— 用户明确说了「只做普通提示」。
 */
object UpdateUi {

    /**
     * 检查并（有新版时）弹窗。
     *
     * @param manual 手动检查：无论有没有新版都给个反馈；
     *               自动检查：没新版就什么都不说
     */
    fun check(
        ctx: Context,
        scope: CoroutineScope,
        manual: Boolean,
        onDownload: (UpdateChecker.Source, String) -> Unit,
    ) {
        val act = ctx as? yhjmew.nibnya.MainActivity ?: return
        if (manual) act.toast(act.getString(R.string.update_checking))

        scope.launch {
            when (val r = UpdateChecker.check(ctx)) {
                is UpdateChecker.Result.Available -> showAvailable(ctx, r, onDownload)
                UpdateChecker.Result.UpToDate ->
                    if (manual) act.toast(act.getString(R.string.update_latest))
                is UpdateChecker.Result.Failed ->
                    if (manual) {
                        act.toast(
                            act.getString(R.string.update_failed) +
                                (r.message.takeIf { it.isNotBlank() }?.let { "：$it" } ?: "")
                        )
                    }
            }
        }
    }

    /** 有新版：标题 + 版本号 + 更新日志（可滚）+ 下载 / 稍后。 */
    private fun showAvailable(
        ctx: Context,
        r: UpdateChecker.Result.Available,
        onDownload: (UpdateChecker.Source, String) -> Unit,
    ) {
        val d = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(4), dp(20), dp(4))
        }

        root.addView(TextView(ctx).apply {
            text = ctx.getString(
                R.string.update_found_fmt,
                UpdateChecker.currentVersion(ctx),
                r.version,
            )
            textSize = 13f
            AppFont.apply(this)
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(8) })

        if (r.changelog.isNotBlank()) {
            /*
             * 更新日志放 ScrollView：清单里的日志可能几十行，
             * 不限高会把对话框的按钮顶出屏幕。
             */
            val maxH = (ctx.resources.displayMetrics.heightPixels * 0.45f).toInt()
            val scroll = object : ScrollView(ctx) {
                override fun onMeasure(w: Int, h: Int) {
                    super.onMeasure(w, MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST))
                }
            }
            scroll.addView(TextView(ctx).apply {
                text = r.changelog
                textSize = 12.5f
                setLineSpacing(dp(3).toFloat(), 1f)
                AppFont.apply(this)
            })
            root.addView(scroll)
        }

        FontAlertDialog.DlgBuilder(ctx)
            .setTitle(ctx.getString(R.string.update_title))
            .setView(root)
            .setPositiveButton(ctx.getString(R.string.update_download)) { _, _ ->
                // 有多个源时先让用户挑；只有一个就直接下
                val src = r.sources.firstOrNull() ?: return@setPositiveButton
                if (r.sources.size > 1) {
                    pickSource(ctx, r.version, r.sources, onDownload)
                } else {
                    onDownload(src, r.version)
                }
            }
            .setNegativeButton(ctx.getString(R.string.update_later), null)
            .show()
    }

    /** 多个下载源时让用户挑一个（国内 / 海外标注在名字后面）。 */
    private fun pickSource(
        ctx: Context,
        version: String,
        sources: List<UpdateChecker.Source>,
        onDownload: (UpdateChecker.Source, String) -> Unit,
    ) {
        val labels = sources.map { s ->
            if (s.region.isBlank()) s.name else "${s.name}  ·  ${s.region}"
        }.toTypedArray()

        FontAlertDialog.DlgBuilder(ctx)
            .setTitle(ctx.getString(R.string.update_pick_source))
            .setItems(labels) { _, which ->
                sources.getOrNull(which)?.let { onDownload(it, version) }
            }
            .setNegativeButton(ctx.getString(R.string.btn_cancel), null)
            .show()
    }

    /**
     * 下载并安装。
     *
     * 用 ProgressDialog 而不是通知：本项目没有通知渠道，
     * 而下载只有几 MB，几十秒就完了 —— 弹个进度条最直观。
     * 用户按返回可以取消（cancelable），协程随之取消。
     */
    fun downloadAndInstall(
        ctx: Context,
        scope: CoroutineScope,
        source: UpdateChecker.Source,
        version: String,
    ) {
        val act = ctx as? yhjmew.nibnya.MainActivity ?: return

        val pd = ProgressDialog(act).apply {
            setTitle(act.getString(R.string.update_downloading))
            setMessage(source.name)
            setProgressStyle(ProgressDialog.STYLE_HORIZONTAL)
            setMax(100)
            setCancelable(true)
            show()
        }

        scope.launch {
            try {
                val file = UpdateChecker.download(ctx, source, "update_$version.apk") { done, total ->
                    act.runOnUiThread {
                        if (total > 0) {
                            val pct = ((done * 100) / total).toInt()
                            pd.progress = pct
                            pd.setMessage(
                                act.getString(
                                    R.string.update_progress_fmt,
                                    pct,
                                    fmtSize(done), fmtSize(total),
                                )
                            )
                        } else {
                            pd.setMessage(fmtSize(done))
                        }
                    }
                }
                withContext(Dispatchers.Main) {
                    if (pd.isShowing) pd.dismiss()
                    /*
                     * 按结果给不同提示（2026-12-21）。
                     *
                     * 原来只有成功/失败两态 —— 上一版缺
                     * REQUEST_INSTALL_PACKAGES 时异常冒到下面那个
                     * catch，用户看到「下载失败」，其实下载早就好了。
                     * 现在把「缺权限」单独拿出来说清楚。
                     */
                    when (UpdateChecker.install(act, file)) {
                        UpdateChecker.InstallResult.STARTED -> Unit
                        UpdateChecker.InstallResult.NEED_PERMISSION ->
                            act.toast(act.getString(R.string.update_need_install_perm))
                        UpdateChecker.InstallResult.FILE_MISSING ->
                            act.toast(act.getString(R.string.update_download_failed))
                        UpdateChecker.InstallResult.FAILED ->
                            act.toast(act.getString(R.string.update_install_failed))
                    }
                }
            } catch (e: Throwable) {
                withContext(Dispatchers.Main) {
                    if (pd.isShowing) pd.dismiss()
                    act.toast(
                        act.getString(R.string.update_download_failed) +
                            (e.message?.let { "：$it" } ?: "")
                    )
                }
            }
        }
    }

    private fun fmtSize(b: Long): String = when {
        b >= 1024L * 1024L -> "%.1f MB".format(b / 1024.0 / 1024.0)
        b >= 1024L -> "%.0f KB".format(b / 1024.0)
        else -> "$b B"
    }
}
