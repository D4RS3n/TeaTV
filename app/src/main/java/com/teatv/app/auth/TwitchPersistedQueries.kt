package com.teatv.app.auth

/**
 * Реестр хэшей Persisted Queries (APQ) для Twitch GQL.
 * Позволяет отправлять мутации без текста запроса, обходя строгие проверки Integrity.
 */
object TwitchPersistedQueries {

    private val hashes = mapOf(
        // Актуальный хэш для операции Follow (проверено 2026-12)
        "FollowButton_FollowUser" to "800e7346bdf7e5278a3c1d3f21b2b56e2639928f86815677a7126b093b2fdd08",

        // Актуальный хэш для операции Unfollow (проверено 2026-12)
        "FollowButton_UnfollowUser" to "f7dae976ebf41c755ae2d758546bfd176b4eeb856656098bb40e0a672ca0d880"
    )

    fun getHash(operationName: String): String? = hashes[operationName]
}