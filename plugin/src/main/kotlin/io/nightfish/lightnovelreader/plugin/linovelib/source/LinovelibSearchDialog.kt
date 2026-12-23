package io.nightfish.lightnovelreader.plugin.linovelib.source

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** API 3 只注入 Application。弹窗借用当前阅读器窗口，不启动插件自己的 Activity。 */
internal class LinovelibSearchDialog(private val context: Context) :
    LinovelibSearchPrompt, Application.ActivityLifecycleCallbacks {
    private val application get() = context.applicationContext as Application
    @Volatile private var windows: LinovelibSearchWindow<Activity>? = null
    private var dialog: AlertDialog? = null

    fun onLoad() {
        windows = LinovelibSearchWindow(::initialWindow, { !it.isFinishing && !it.isDestroyed }) {
            Toast.makeText(application, "请切到桌面再返回阅读器，搜索验证会自动继续", Toast.LENGTH_LONG).show()
        }
        application.registerActivityLifecycleCallbacks(this)
    }

    fun onUnload() {
        val previous = windows ?: return
        windows = null
        application.unregisterActivityLifecycleCallbacks(this)
        Handler(Looper.getMainLooper()).post {
            previous.close()
            dialog?.dismiss()
        }
    }

    override fun onActivityResumed(activity: Activity) {
        windows?.resume(activity)
    }

    override fun onActivityPaused(activity: Activity) {
        windows?.pause(activity)
    }

    override fun onActivityDestroyed(activity: Activity) {
        windows?.pause(activity)
        if (dialog?.ownerActivity === activity) dialog?.dismiss()
    }

    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit

    private fun initialWindow(): Activity? {
        // 在设置中刚启用插件时，当前窗口可能已经完成 onResume。
        if (Build.VERSION.SDK_INT >= 29) {
            val root = WindowInspector.getGlobalWindowViews().firstOrNull { it.hasWindowFocus() }
            var owner = root?.findViewById<View>(android.R.id.content)?.context
            while (owner is ContextWrapper) {
                if (owner is Activity) return owner
                owner = owner.baseContext
            }
        }
        return null
    }

    override suspend fun ask(image: ByteArray, retry: Boolean): SearchAnswer {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(image, 0, image.size, bounds)
        require(bounds.outWidth in 1..2048 && bounds.outHeight in 1..1024)
        val picture = requireNotNull(BitmapFactory.decodeByteArray(image, 0, image.size))
        return withContext(Dispatchers.Main) {
            val owner = windows ?: throw SearchVerificationCancelled()
            var result: SearchAnswer?
            do {
                // 旋转屏幕只替换窗口，继续用原图和原来的验证请求。
                val answer = CompletableDeferred<SearchAnswer?>()
                val visible = createDialog(owner.await(), picture, retry, answer)
                dialog = visible
                try {
                    visible.show()
                    result = answer.await()
                } finally {
                    dialog = null
                    visible.dismiss()
                }
            } while (result == null)
            result
        }
    }

    private fun createDialog(
        activity: Activity, bitmap: Bitmap, retry: Boolean, answer: CompletableDeferred<SearchAnswer?>
    ): AlertDialog {
        val builder = AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
        val ui = builder.context
        fun dp(value: Int) = (value * ui.resources.displayMetrics.density + 0.5f).toInt()
        val input = EditText(ui).apply {
            hint = "输入 4 位字母或数字"
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            filters = arrayOf(InputFilter.LengthFilter(4))
            imeOptions = EditorInfo.IME_ACTION_DONE
            isSaveEnabled = false
            if (Build.VERSION.SDK_INT >= 26) {
                imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            }
        }
        val content = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(12), dp(24), 0)
            addView(TextView(ui).apply {
                text = if (retry) "验证未通过，请按新图重新输入。" else "验证通过后自动继续搜索，免验证时长由原站决定。"
            })
            addView(ImageView(ui).apply {
                setImageBitmap(bitmap)
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = "原站验证码，点击换一张"
                setPadding(0, dp(8), 0, dp(8))
                setOnClickListener { answer.complete(SearchAnswer.Refresh) }
            }, LinearLayout.LayoutParams.MATCH_PARENT, dp(88))
            addView(input)
        }
        fun submit() {
            val code = input.text.toString()
            if (SEARCH_CODE.matches(code)) answer.complete(SearchAnswer.Submit(code))
            else input.error = "请输入图片中的 4 位字母或数字"
        }
        input.setOnEditorActionListener { _, action, _ ->
            if (action != EditorInfo.IME_ACTION_DONE) false else {
                submit()
                true
            }
        }
        return builder.setTitle("Linovelib 搜索验证")
            .setView(content)
            .setNeutralButton("换一张") { _, _ -> answer.complete(SearchAnswer.Refresh) }
            .setNegativeButton("取消", null)
            .setPositiveButton("验证并搜索", null)
            .setOnDismissListener {
                answer.complete(if (activity.isChangingConfigurations) null else SearchAnswer.Cancel)
            }
            .create().apply {
                setOwnerActivity(activity)
                setCanceledOnTouchOutside(false)
                window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
                setOnShowListener {
                    input.requestFocus()
                    getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { submit() }
                }
            }
    }
}
