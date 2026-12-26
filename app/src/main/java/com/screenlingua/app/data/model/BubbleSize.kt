package com.screenlingua.app.data.model

enum class BubbleSize(
    val sizeDp: Int,
    val iconSizeDp: Int,
    val label: String
) {
    SMALL(sizeDp = 44, iconSizeDp = 20, label = "Small"),
    MEDIUM(sizeDp = 54, iconSizeDp = 25, label = "Medium"),
    LARGE(sizeDp = 64, iconSizeDp = 30, label = "Large");

    companion object {
        fun fromName(name: String?): BubbleSize =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: MEDIUM
    }
}
