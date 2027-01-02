package com.shigarui.sorted.storage

import java.io.IOException

/** Rules use the current preferences. A manual confirmation fixes the destination for each item. */
enum class DeleteMode {
    DEFAULT, REQUIRE_TRASH, BYPASS_TRASH;

    fun destination(lookup: () -> Trash?): Trash? = when (this) {
        DEFAULT -> lookup()
        REQUIRE_TRASH -> lookup() ?: throw IOException("Trash is no longer available. Item kept.")
        BYPASS_TRASH -> null
    }

    companion object {
        fun confirmed(eligible: Boolean, bypass: Boolean) =
            if (eligible && !bypass) REQUIRE_TRASH else BYPASS_TRASH
    }
}
