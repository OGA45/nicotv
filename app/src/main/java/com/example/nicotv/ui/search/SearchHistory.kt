package com.example.nicotv.ui.search

import android.content.Context

/** Last ~10 search keywords in SharedPreferences (newline separated, newest first). */
class SearchHistory(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("search_history", Context.MODE_PRIVATE)

    fun load(): List<String> =
        prefs.getString(KEY, "")!!.split('\n').filter { it.isNotBlank() }

    fun add(keyword: String): List<String> {
        val list = (listOf(keyword) + load().filter { it != keyword }).take(MAX)
        prefs.edit().putString(KEY, list.joinToString("\n")).apply()
        return list
    }

    fun clear() { prefs.edit().remove(KEY).apply() }

    private companion object {
        const val KEY = "keywords"
        const val MAX = 10
    }
}
