package com.example.nicotv.ui.nav

import android.net.Uri
import com.example.nicotv.data.model.OwnerType

object Routes {
    /** Startup account picker (start destination on a fresh launch with accounts saved; see NicoNavGraph). */
    const val PICKER = "accountPicker"
    const val HOME = "home"
    const val SEARCH = "search"
    /** ニコニコ生放送 home (program lists). A main section of the nav rail. */
    const val LIVE_HOME = "liveHome"
    const val HISTORY = "history"
    const val MYLISTS = "mylists"
    const val MYLIST = "mylist/{id}"
    const val WATCH_LATER = "watchLater"
    const val SETTINGS = "settings"
    /** Accounts on this TV (switch / add / log out). Opened from the drawer's account item and from settings. */
    const val ACCOUNTS = "accounts"
    const val DETAIL = "detail/{videoId}"
    const val PLAYER = "player/{videoId}"
    const val LOGIN = "login"
    /** `type` is OwnerType.routeKey ("user" | "channel"). */
    const val UPLOADER = "uploader/{type}/{id}"

    /** ニコニコ生放送 / タイムシフト player. `programId` is `lv…` (see LiveEndpoints.isValidProgramId). */
    const val LIVE = "live/{programId}"

    /** Exact tag search. The tag is any text, so it is always [Uri.encode]d. */
    const val TAG = "tag/{tag}"

    fun mylist(id: String) = "mylist/$id"
    fun detail(videoId: String) = "detail/$videoId"
    fun player(videoId: String) = "player/$videoId"
    fun tag(tag: String) = "tag/${Uri.encode(tag)}"
    fun live(programId: String) = "live/${Uri.encode(programId)}"
    fun uploader(type: OwnerType, id: String) = "uploader/${type.routeKey}/${Uri.encode(id)}"
}
