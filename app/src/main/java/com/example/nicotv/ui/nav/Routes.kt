package com.example.nicotv.ui.nav

object Routes {
    const val HOME = "home"
    const val SEARCH = "search"
    const val HISTORY = "history"
    const val MYLISTS = "mylists"
    const val MYLIST = "mylist/{id}"
    const val WATCH_LATER = "watchLater"
    const val SETTINGS = "settings"
    const val DETAIL = "detail/{videoId}"
    const val PLAYER = "player/{videoId}"
    const val LOGIN = "login"

    fun mylist(id: String) = "mylist/$id"
    fun detail(videoId: String) = "detail/$videoId"
    fun player(videoId: String) = "player/$videoId"
}
