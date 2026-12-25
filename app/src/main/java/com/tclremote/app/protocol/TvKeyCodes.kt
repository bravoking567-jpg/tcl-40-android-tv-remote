package com.tclremote.app.protocol

/**
 * Verified RemoteKeyCode & RemoteDirection values from remotemessage.proto.
 */
object TvKeyCodes {
    // RemoteDirection
    const val DIR_START_LONG = 1
    const val DIR_END_LONG = 2
    const val DIR_SHORT = 3

    // Navigation & Core
    const val KEYCODE_HOME = 3
    const val KEYCODE_BACK = 4
    const val KEYCODE_DPAD_UP = 19
    const val KEYCODE_DPAD_DOWN = 20
    const val KEYCODE_DPAD_LEFT = 21
    const val KEYCODE_DPAD_RIGHT = 22
    const val KEYCODE_DPAD_CENTER = 23

    // Volume & Power
    const val KEYCODE_VOLUME_UP = 24
    const val KEYCODE_VOLUME_DOWN = 25
    const val KEYCODE_POWER = 26
    const val KEYCODE_VOLUME_MUTE = 164

    // Digits 0-9
    const val KEYCODE_0 = 7
    const val KEYCODE_1 = 8
    const val KEYCODE_2 = 9
    const val KEYCODE_3 = 10
    const val KEYCODE_4 = 11
    const val KEYCODE_5 = 12
    const val KEYCODE_6 = 13
    const val KEYCODE_7 = 14
    const val KEYCODE_8 = 15
    const val KEYCODE_9 = 16
    const val KEYCODE_ENTER = 66
    const val KEYCODE_DEL = 67

    // Menu, Search, Assistant, Settings, Channels, TV
    const val KEYCODE_MENU = 82
    const val KEYCODE_SEARCH = 84
    const val KEYCODE_INFO = 165
    const val KEYCODE_CHANNEL_UP = 166
    const val KEYCODE_CHANNEL_DOWN = 167
    const val KEYCODE_TV = 170
    const val KEYCODE_GUIDE = 172
    const val KEYCODE_BOOKMARK = 174
    const val KEYCODE_CAPTIONS = 175
    const val KEYCODE_SETTINGS = 176
    const val KEYCODE_TV_INPUT = 178
    const val KEYCODE_LAST_CHANNEL = 229
    const val KEYCODE_VOICE_ASSIST = 231
    const val KEYCODE_ALL_APPS = 284

    // Color keys
    const val KEYCODE_PROG_RED = 183
    const val KEYCODE_PROG_GREEN = 184
    const val KEYCODE_PROG_YELLOW = 185
    const val KEYCODE_PROG_BLUE = 186

    // Media playback
    const val KEYCODE_MEDIA_PLAY_PAUSE = 85
    const val KEYCODE_MEDIA_STOP = 86
    const val KEYCODE_MEDIA_NEXT = 87
    const val KEYCODE_MEDIA_PREVIOUS = 88
    const val KEYCODE_MEDIA_REWIND = 89
    const val KEYCODE_MEDIA_FAST_FORWARD = 90

    // Feature bitmask flags from remote.py
    const val FEATURE_PING = 1 shl 0
    const val FEATURE_KEY = 1 shl 1
    const val FEATURE_IME = 1 shl 2
    const val FEATURE_VOICE = 1 shl 3
    const val FEATURE_POWER = 1 shl 5
    const val FEATURE_VOLUME = 1 shl 6
    const val FEATURE_APP_LINK = 1 shl 9

    const val DEFAULT_REQUESTED_FEATURES =
        FEATURE_PING or FEATURE_KEY or FEATURE_IME or FEATURE_POWER or FEATURE_VOLUME or FEATURE_APP_LINK

    // Default app launch deep links for the 6 white pill buttons on the TCL RC902V remote
    const val DEFAULT_NETFLIX_LINK = "https://www.netflix.com/title"
    const val DEFAULT_PRIME_LINK = "https://app.primevideo.com"
    const val DEFAULT_GUARD_LINK = "market://launch?id=com.tcl.guard"
    const val DEFAULT_MEDIA_LINK = "market://launch?id=com.tcl.ui_mediaCenter"
    const val DEFAULT_YOUTUBE_LINK = "https://www.youtube.com"
    const val DEFAULT_TCL_CHANNEL_LINK = "market://launch?id=com.tcl.channel"
}
