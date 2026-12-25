package com.antigravity.remoteapp

import android.widget.ImageView

/** Local bundled file-type icons. Every icon ships inside the APK; nothing is fetched at runtime. */
internal object FileTypeIcons {
    fun iconRes(path: String): Int {
        val lower = path.trim().lowercase()
        val ext = lower.substringAfterLast('.', lower.substringAfterLast('/', ""))
        return when (ext) {
            "kt", "kts", "java", "py", "js", "jsx", "ts", "tsx", "c", "cc", "cpp", "h", "hpp",
            "cs", "go", "rs", "rb", "php", "swift", "dart", "html", "htm", "css", "scss", "less",
            "sql", "xml", "sh", "bash", "ps1", "bat", "cmd", "gradle", "vue", "svelte" ->
                R.drawable.ic_file_code
            "md", "markdown", "mdx", "txt", "rst", "adoc" -> R.drawable.ic_file_markdown
            "json", "yaml", "yml", "toml", "lock" -> R.drawable.ic_file_json
            "png", "jpg", "jpeg", "webp", "gif", "svg", "bmp", "ico", "avif", "heic" ->
                R.drawable.ic_file_image
            "properties", "ini", "cfg", "conf", "env", "config", "gitignore", "editorconfig" ->
                R.drawable.ic_file_config
            else -> R.drawable.ic_file_other
        }
    }

    fun apply(view: ImageView, path: String) {
        view.setImageResource(iconRes(path))
        view.clearColorFilter()
    }
}
