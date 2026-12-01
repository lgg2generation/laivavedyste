package lt.ekdev.learnunlock.domain.media

/** What a lesson shows besides its title and Markdown body (FR-16, FR-23). */
sealed interface LessonMedia {
    /** Text and link lessons. */
    data object None : LessonMedia

    /** A youtube lesson: the clip and how much of it was watched. */
    data class Video(val watch: VideoWatch) : LessonMedia {
        /** A new video lesson may be marked read once watched, or when it cannot play. */
        val mayMarkRead: Boolean get() = watch.isDone || watch.unavailable != null
    }

    /** An image lesson: [url] is shown as text unless [mayLoad] (`ImagePolicy.mayLoad`). */
    data class Image(val url: String?, val mayLoad: Boolean) : LessonMedia
}
