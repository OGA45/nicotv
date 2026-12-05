package com.example.nicotv.ui.components

import androidx.core.text.HtmlCompat

fun formatCount(n: Long): String = when {
    n >= 100_000_000 -> "%.1f億".format(n / 100_000_000.0)
    n >= 10_000 -> "%.1f万".format(n / 10_000.0)
    else -> n.toString()
}

fun stripHtml(html: String): String =
    HtmlCompat.fromHtml(html.replace("<br />", "\n").replace("<br>", "\n"), HtmlCompat.FROM_HTML_MODE_LEGACY)
        .toString().trim()
