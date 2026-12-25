package com.antigravity.remoteapp

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Typeface
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.util.Locale

/** Native file/code/image preview opened directly from edited or created file rows. */
internal object FilePreviewDialog {

    fun formatSize(bytes: Long): String {
        if (bytes <= 0L) return ""
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2f GB", gb)
    }

    fun show(
        context: Context,
        palette: ShellPalette,
        file: JSONObject,
        loading: Boolean = false,
        error: String? = null,
        bitmap: Bitmap? = null,
        sizeBytes: Long = 0L,
        mime: String = "",
        onRetry: (() -> Unit)? = null,
        onDownload: (() -> Unit)? = null
    ): android.app.AlertDialog {
        val uri = file.optString("uri", file.optString("p", "")).trim()
        val name = file.optString("name", file.optString("n", "")).trim()
            .ifEmpty { uri.substringAfterLast('/').ifEmpty { "File" } }
        val added = file.optInt("added", file.optInt("a", 0))
        val removed = file.optInt("removed", file.optInt("d", 0))
        val code = file.optString("text", file.optString("diff", "")).trimEnd()
        val isImage = bitmap != null || FileDownloadManager.isImageName(name) || mime.startsWith("image/")

        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.shellDp(18), context.shellDp(4), context.shellDp(18), context.shellDp(6))
        }
        val metaRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        metaRow.addView(ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(context.shellDp(30), context.shellDp(30))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            FileTypeIcons.apply(this, name.ifEmpty { uri })
        })
        metaRow.addView(TextView(context).apply {
            text = name
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f)
            typeface = ShellFonts.medium(context)
            includeFontPadding = false
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(context.shellDp(10), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (added > 0) {
            metaRow.addView(TextView(context).apply {
                text = "+$added"
                setTextColor(ConvStyle.GREEN)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = ShellFonts.medium(context)
                setPadding(context.shellDp(8), 0, 0, 0)
            })
        }
        if (removed > 0) {
            metaRow.addView(TextView(context).apply {
                text = "-$removed"
                setTextColor(ConvStyle.RED)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = ShellFonts.medium(context)
                setPadding(context.shellDp(4), 0, 0, 0)
            })
        }
        content.addView(
            metaRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )

        if (uri.isNotBlank()) {
            content.addView(TextView(context).apply {
                text = uri.removePrefix("file://")
                setTextColor(palette.textSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = Typeface.MONOSPACE
                setPadding(0, context.shellDp(8), 0, context.shellDp(6))
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.MIDDLE
            })
        }
        val infoParts = ArrayList<String>()
        val sizeText = formatSize(sizeBytes)
        if (sizeText.isNotBlank()) infoParts.add(sizeText)
        if (mime.isNotBlank()) infoParts.add(mime)
        if (infoParts.isNotEmpty()) {
            content.addView(TextView(context).apply {
                text = infoParts.joinToString(" · ")
                setTextColor(palette.textSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = ShellFonts.regular(context)
                setPadding(0, 0, 0, context.shellDp(8))
            })
        }

        val maxBodyH = minOf(
            (context.resources.displayMetrics.heightPixels * 0.46f).toInt(),
            context.shellDp(380)
        ).coerceAtLeast(context.shellDp(120))

        when {
            loading -> {
                val box = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setPadding(0, context.shellDp(26), 0, context.shellDp(26))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }
                box.addView(ProgressBar(context, null, android.R.attr.progressBarStyleSmall).apply {
                    isIndeterminate = true
                    layoutParams = LinearLayout.LayoutParams(context.shellDp(26), context.shellDp(26))
                })
                box.addView(TextView(context).apply {
                    text = "Loading file…"
                    setTextColor(palette.textSecondary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    setPadding(0, context.shellDp(10), 0, 0)
                })
                content.addView(box)
            }
            error != null -> {
                content.addView(TextView(context).apply {
                    text = error
                    setTextColor(palette.textSecondary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    typeface = ShellFonts.regular(context)
                    setLineSpacing(context.shellDp(2).toFloat(), 1f)
                    setPadding(context.shellDp(2), context.shellDp(6), context.shellDp(2), context.shellDp(10))
                })
            }
            bitmap != null -> {
                content.addView(ImageView(context).apply {
                    setImageBitmap(bitmap)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    adjustViewBounds = true
                    maxHeight = maxBodyH
                    contentDescription = name
                    background = shellRoundedBg(palette.background, context.shellDp(14).toFloat())
                    setPadding(context.shellDp(6), context.shellDp(6), context.shellDp(6), context.shellDp(6))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                })
            }
            isImage -> {
                content.addView(TextView(context).apply {
                    text = "Image preview is unavailable right now. Download the file to view it locally."
                    setTextColor(palette.textSecondary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    typeface = ShellFonts.regular(context)
                    setLineSpacing(context.shellDp(2).toFloat(), 1f)
                    setPadding(context.shellDp(2), context.shellDp(10), context.shellDp(2), context.shellDp(12))
                })
            }
            else -> {
                val maxLinesEst = code.count { it == '\n' } + 1
                val approxH = (maxLinesEst * context.shellDp(17) + context.shellDp(24))
                    .coerceIn(context.shellDp(84), maxBodyH)
                val scroll = ScrollView(context).apply {
                    isFillViewport = false
                    isVerticalScrollBarEnabled = true
                    overScrollMode = ScrollView.OVER_SCROLL_IF_CONTENT_SCROLLS
                    background = shellRoundedBg(palette.background, context.shellDp(14).toFloat())
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        approxH
                    )
                }
                val codeView = TextView(context).apply {
                    setTextColor(palette.text)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f)
                    typeface = Typeface.MONOSPACE
                    includeFontPadding = false
                    setLineSpacing(
                        TypedValue.applyDimension(
                            TypedValue.COMPLEX_UNIT_SP, 2.2f, resources.displayMetrics
                        ), 1f
                    )
                    setPadding(context.shellDp(12), context.shellDp(10), context.shellDp(12), context.shellDp(12))
                    setTextIsSelectable(true)
                    if (code.isNotEmpty()) {
                        if (looksLikeDiff(code)) {
                            setText(colorizedDiff(code), TextView.BufferType.SPANNABLE)
                        } else {
                            text = code
                        }
                    } else {
                        text = if (onRetry != null || onDownload != null) {
                            "No preview content is available yet. Retry or download the file."
                        } else {
                            "No content preview is available for this file."
                        }
                        setTextColor(palette.textSecondary)
                    }
                }
                scroll.addView(
                    codeView,
                    ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                )
                content.addView(scroll)
            }
        }

        var posLabel: String? = null
        var neuLabel: String? = null
        val negLabel = "Close"
        if (!loading) {
            when {
                error != null -> {
                    if (onRetry != null) {
                        posLabel = "Retry"
                        if (onDownload != null) neuLabel = "Download"
                    } else if (onDownload != null) {
                        posLabel = "Download"
                    }
                }
                bitmap != null -> {
                    if (onDownload != null) posLabel = "Download"
                }
                isImage -> {
                    if (onDownload != null) posLabel = "Download"
                    else if (onRetry != null) posLabel = "Retry"
                }
                else -> {
                    if (code.isNotEmpty()) {
                        posLabel = "Copy"
                        if (onDownload != null) neuLabel = "Download"
                    } else if (onRetry != null) {
                        posLabel = "Retry"
                        if (onDownload != null) neuLabel = "Download"
                    } else if (onDownload != null) {
                        posLabel = "Download"
                    }
                }
            }
        }

        val title = if (loading || error != null) "File" else "File preview"
        return ShellDialog.showCustom(
            context = context,
            palette = palette,
            title = title,
            content = content,
            positiveLabel = posLabel,
            negativeLabel = negLabel,
            neutralLabel = neuLabel,
            onPositive = {
                when (posLabel) {
                    "Copy" -> {
                        try {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("Antigravity file", code))
                            Toast.makeText(context, "Copied file content", Toast.LENGTH_SHORT).show()
                        } catch (_: Exception) {
                        }
                    }
                    "Retry" -> onRetry?.invoke()
                    "Download" -> onDownload?.invoke()
                }
            },
            onNeutral = {
                when (neuLabel) {
                    "Download" -> onDownload?.invoke()
                    "Retry" -> onRetry?.invoke()
                }
            }
        )
    }

    private fun looksLikeDiff(raw: String): Boolean {
        var plus = false
        var minus = false
        var hunk = false
        for (line in raw.lineSequence()) {
            if (line.startsWith("@@")) hunk = true
            else if (line.startsWith("+") && !line.startsWith("+++")) plus = true
            else if (line.startsWith("-") && !line.startsWith("---")) minus = true
        }
        return hunk || (plus && minus)
    }

    private fun colorizedDiff(raw: String): CharSequence {
        val sb = SpannableStringBuilder()
        val lines = raw.replace("\r\n", "\n").split('\n')
        lines.forEachIndexed { idx, line ->
            val start = sb.length
            sb.append(line)
            val end = sb.length
            val color = when {
                line.startsWith("+") && !line.startsWith("+++") -> ConvStyle.GREEN
                line.startsWith("-") && !line.startsWith("---") -> ConvStyle.RED
                line.startsWith("@@") -> ConvStyle.ACCENT_DARK
                else -> ConvStyle.TEXT_SOFT
            }
            sb.setSpan(ForegroundColorSpan(color), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (idx != lines.lastIndex) sb.append('\n')
        }
        return sb
    }
}
