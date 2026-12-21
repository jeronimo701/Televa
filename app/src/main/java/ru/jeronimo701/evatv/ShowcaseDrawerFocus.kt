package ru.jeronimo701.evatv

/** Arrow navigation stays with the list until its first category is reached. */
internal object ShowcaseDrawerFocus {
    const val firstCategory = 0

    fun upEntersSearch(selectedRow: Int, activeRow: Int): Boolean =
        (if (selectedRow >= firstCategory) selectedRow else activeRow) == firstCategory
}