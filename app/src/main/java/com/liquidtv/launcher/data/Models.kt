package com.liquidtv.launcher.data

import android.graphics.drawable.Drawable

enum class Platform(val displayName: String, val packageName: String, val badgeColor: Int) {
    NETFLIX("Netflix", "com.netflix.ninja", 0xFFE50914.toInt()),
    HOTSTAR("JioHotstar", "in.startv.hotstar", 0xFF0F62FE.toInt()),
    PRIME("Prime Video", "com.amazon.amazonvideo.livingroom", 0xFF00719C.toInt()),
    SONYLIV("SonyLIV", "com.sonyliv", 0xFF7C3AED.toInt()),
    YOUTUBE("YouTube", "com.google.android.youtube.tv", 0xFFDC2626.toInt())
}

enum class GenreBucket(val title: String) {
    SCIFI_MYSTERY("Sci-Fi & Mind-Bending"),
    INDIAN("Indian Picks & Originals"),
    THRILLER("Mystery & Edge Thrillers"),
    ACTION_HERO("Action & Superhero")
}

enum class AppCategory(val label: String) {
    ALL("All Apps"),
    STREAMING("Streaming"),
    TOOLS("Tools & Media"),
    UNINSTALL("Uninstall Apps")
}

data class MediaItem(
    val id: String,
    val title: String,
    val year: Int,
    val rating: String,
    val runtimeOrSeasons: String,
    val primaryBucket: GenreBucket,
    val tags: List<String>,
    val platform: Platform,
    val directUri: String?,
    val synopsis: String,
    val accentColor: Int,
    val secondaryColor: Int,
    val isMovie: Boolean = true,
    val artworkTerm: String = title,
    val isTrending: Boolean = false,
    val trailerVideoId: String? = null,
    val posterUrl: String? = null
)

data class AppEntry(
    val packageName: String,
    val label: String,
    val banner: Drawable?,
    val icon: Drawable?,
    val isFavorite: Boolean,
    val category: AppCategory,
    val isUninstallable: Boolean = false
)
