package com.hyperboom.ui

/** Verified from the local upstream LICENSE/NOTICE and repository remotes.
 * This is attribution metadata, not a claim that every HyperBoom subsystem is
 * implemented by either library. No project/author identity is invented.
 */
object OpenSourceCredits {
    data class Library(val id: String, val name: String, val repository: String, val license: String, val assets: List<String>)
    val libraries = listOf(
        Library("novatext", "Nova Text", "https://github.com/CashewTeam/BigBang_NovaText", "GPL-3.0",
            listOf("licenses/novatext-notice.txt", "licenses/novatext-gpl3.txt", "licenses/novatext-apache2.txt")),
        Library("miuix", "Miuix", "https://github.com/compose-miuix-ui/miuix", "Apache-2.0",
            listOf("licenses/miuix-apache2.txt")),
    )
    fun find(id: String): Library? = libraries.firstOrNull { it.id == id }
}
