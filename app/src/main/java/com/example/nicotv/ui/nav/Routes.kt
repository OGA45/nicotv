package com.example.nicotv.ui.nav

import android.net.Uri
import com.example.nicotv.data.model.OwnerType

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
    /** `type` is OwnerType.routeKey ("user" | "channel"). */
    const val UPLOADER = "uploader/{type}/{id}"

    fun mylist(id: String) = "mylist/$id"
    fun detail(videoId: String) = "detail/$videoId"
    fun player(videoId: String) = "player/$videoId"
    fun uploader(type: OwnerType, id: String) = "uploader/${type.routeKey}/${Uri.encode(id)}"
}
