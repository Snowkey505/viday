package com.vidayapi.loadtest

import com.vidayapi.loadtest.http.LoadHttpClient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

class UserSession(
    private val config: LoadConfig,
    private val seed: SeedData,
    private val http: LoadHttpClient,
) {
    /**
     * ЛР7: исходный метод имел Cyclomatic Complexity 37. Разбор action и
     * инъекции ошибок вынесены в helper'ы; порядок запросов и break-условия
     * сохранены побайтово.
     */
    suspend fun execute(workerId: Int, iteration: Long, phase: String) {
        if (config.workload == "public") {
            executePublic(workerId, iteration, phase)
            return
        }
        val seedValue = workerId * 1_000_003L + iteration
        val username = seed.users.pick(seedValue)
        val videoId = seed.videoIds.pick(seedValue)
        val playlistId = seed.playlistIds.pick(seedValue shr 3)
        val creatorId = seed.creatorIds.pick(seedValue shr 5)
        val errorCount = (config.errorRate * 10).toInt()
        val actions = actionsFor(errorCount)
        val state = SessionState()

        for (action in actions) {
            if (!performAction(action, username, videoId, playlistId, creatorId, workerId, iteration, phase, state)) break
        }

        injectErrors(errorCount, seedValue, username, phase, state.token)
    }

    private suspend fun performAction(
        action: String,
        username: String,
        videoId: Int,
        playlistId: Int,
        creatorId: Int,
        workerId: Int,
        iteration: Long,
        phase: String,
        state: SessionState,
    ): Boolean {
        val proceed = when (action) {
            "login" -> loginAction(username, phase, state)
            else -> executeReadAction(action, videoId, playlistId, phase, state)
                ?: executeWriteAction(action, videoId, creatorId, workerId, iteration, phase, state)
                ?: true
        }
        return proceed && !shouldBreak(action, state.token)
    }

    private fun actionsFor(errorCount: Int) = when (10 - errorCount) {
        10 -> listOf("login", "feed", "video", "playlist", "available", "create", "add", "delete", "follow", "unfollow")
        9 -> listOf("login", "feed", "video", "available", "create", "add", "delete", "follow", "unfollow")
        else -> listOf("login", "feed", "video", "available", "playlist", "create", "add", "delete")
    }

    private class SessionState {
        var token: String? = null
        var newPlaylistId: Int? = null
    }

    private suspend fun loginAction(username: String, phase: String, state: SessionState): Boolean {
        val response = http.request(
            "POST", "/api/auth/login", "login", phase,
            body = json("username" to username, "password" to config.password),
        )
        if (response.status != 200) return false
        state.token = response.jsonString("token")
        return true
    }

    /** null — action не относится к чтению и должен обработаться write-helper'ом. */
    private suspend fun executeReadAction(
        action: String,
        videoId: Int,
        playlistId: Int,
        phase: String,
        state: SessionState,
    ): Boolean? = when (action) {
        "feed" -> { http.request("GET", "/api/videos?page=0&size=20", "feed", phase); true }
        "video" -> { http.request("GET", "/api/videos/$videoId", "video_detail", phase); true }
        "available" -> { state.token?.let { http.request("GET", "/api/playlists/available", "available_playlists", phase, it) }; true }
        "playlist" -> { state.token?.let { http.request("GET", "/api/playlists/$playlistId", "playlist_detail", phase, it) }; true }
        else -> null
    }

    /** null — action не относится к записи. */
    private suspend fun executeWriteAction(
        action: String,
        videoId: Int,
        creatorId: Int,
        workerId: Int,
        iteration: Long,
        phase: String,
        state: SessionState,
    ): Boolean? = when (action) {
        "create" -> { createPlaylist(workerId, iteration, phase, state); true }
        "add" -> { addContent(videoId, phase, state); true }
        "delete" -> { deletePlaylist(phase, state); true }
        "follow" -> { state.token?.let { http.request("POST", "/api/users/$creatorId/follow", "follow", phase, it) }; true }
        "unfollow" -> { state.token?.let { http.request("DELETE", "/api/users/$creatorId/follow", "unfollow", phase, it) }; true }
        else -> null
    }

    private suspend fun createPlaylist(workerId: Int, iteration: Long, phase: String, state: SessionState) {
        state.token?.let {
            val name = "lt-${config.runId}-$workerId-$iteration-${System.currentTimeMillis()}"
            val response = http.request(
                "POST", "/api/playlists", "create_playlist", phase, it,
                json("name" to name, "accessType" to "PUBLIC"),
            )
            if (response.status == 201) state.newPlaylistId = response.jsonInt("id")
        }
    }

    private suspend fun addContent(videoId: Int, phase: String, state: SessionState) {
        if (state.token != null && state.newPlaylistId != null) {
            http.request(
                "POST", "/api/playlists/${state.newPlaylistId}/contents", "add_content", phase, state.token,
                json("contentId" to videoId, "position" to 1),
            )
        }
    }

    private suspend fun deletePlaylist(phase: String, state: SessionState) {
        if (state.token != null && state.newPlaylistId != null) {
            http.request("DELETE", "/api/playlists/${state.newPlaylistId}", "delete_playlist", phase, state.token)
            state.newPlaylistId = null
        }
    }

    private fun shouldBreak(action: String, token: String?): Boolean =
        action != "login" && action != "feed" && action != "video" && token == null

    private suspend fun injectErrors(
        errorCount: Int,
        seedValue: Long,
        username: String,
        phase: String,
        token: String?,
    ) {
        repeat(errorCount) { index ->
            when (((seedValue + index) % ERROR_TYPES.size).toInt()) {
                0 -> http.request(
                    "POST", "/api/auth/login", "error_invalid_login", phase,
                    body = json("username" to username, "password" to "definitely-wrong-password"),
                    injectedError = true,
                )
                1 -> http.request(
                    "POST", "/api/playlists", "error_unauthorized_playlist", phase,
                    body = json("name" to "unauthorized-$seedValue", "accessType" to "PUBLIC"),
                    injectedError = true,
                )
                2 -> http.request(
                    "POST", "/api/playlists", "error_invalid_playlist", phase, token,
                    json("name" to "", "accessType" to "PUBLIC"), true,
                )
                else -> http.request(
                    "GET", "/api/users/99999999", "error_not_found_user", phase, token,
                    injectedError = true,
                )
            }
        }
    }

    private suspend fun executePublic(workerId: Int, iteration: Long, phase: String) {
        val sessionSeed = workerId * 1_000_003L + iteration
        val videoId = seed.videoIds.pick(sessionSeed)
        http.request("GET", "/api/videos?page=0&size=20", "feed", phase)
        http.request("GET", "/api/videos/$videoId", "video_detail", phase)
        http.request("GET", "/api/streams/live", "live_streams", phase)
    }

    private fun json(vararg values: Pair<String, Any>): String = buildJsonObject {
        values.forEach { (key, value) ->
            when (value) {
                is String -> put(key, value)
                is Int -> put(key, value)
                else -> error("unsupported JSON value")
            }
        }
    }.toString()

    private fun com.vidayapi.loadtest.http.LoadResponse.jsonString(key: String): String? = try {
        Json.parseToJsonElement(body).jsonObject[key]?.jsonPrimitive?.content
    } catch (_: Exception) {
        null
    }

    private fun com.vidayapi.loadtest.http.LoadResponse.jsonInt(key: String): Int? = try {
        Json.parseToJsonElement(body).jsonObject[key]?.jsonPrimitive?.intOrNull
    } catch (_: Exception) {
        null
    }

    private fun <T> List<T>.pick(index: Long): T = this[Math.floorMod(index, size.toLong()).toInt()]

    companion object {
        private val ERROR_TYPES = listOf("invalid_login", "unauthorized_playlist", "invalid_playlist", "not_found_user")
    }
}
