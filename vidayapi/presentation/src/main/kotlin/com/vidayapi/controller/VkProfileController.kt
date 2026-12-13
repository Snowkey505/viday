package com.vidayapi.controller

import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

/** Admin confirms account ownership and explicit opt-in out of band. No arbitrary self-linking. */
@RestController
class VkProfileController(private val jdbc: JdbcTemplate) {
    data class VkLinkRequest(val vkUserId: Long, val consentConfirmed: Boolean = false)

    @PutMapping("/api/admin/users/{userId}/vk-profile")
    fun link(
        @PathVariable userId: Int,
        @RequestBody request: VkLinkRequest,
        @AuthenticationPrincipal principal: UserDetails?,
    ): ResponseEntity<Any> {
        if (principal?.authorities?.none { it.authority == "ROLE_ADMIN" } != false) {
            return ResponseEntity.status(403).body(mapOf("error" to "Admin required"))
        }
        if (request.vkUserId <= 0 || !request.consentConfirmed) {
            return ResponseEntity.badRequest().body(mapOf("error" to "Positive VK ID and verified consent required"))
        }
        return try {
            val count = jdbc.update("""INSERT INTO viday.vk_profile(user_id,vk_user_id)
                SELECT id,? FROM viday."user" WHERE id=?
                ON CONFLICT(user_id) DO UPDATE SET vk_user_id=excluded.vk_user_id,consent_at=now()""",
                request.vkUserId, userId)
            if (count == 0) ResponseEntity.notFound().build()
            else ResponseEntity.noContent().build()
        } catch (_: DataIntegrityViolationException) {
            ResponseEntity.status(409).body(mapOf("error" to "VK ID already linked"))
        }
    }

    @GetMapping("/api/users/me/vk-profile")
    fun own(@AuthenticationPrincipal principal: UserDetails?): ResponseEntity<Any> {
        val userId = principal?.username?.toIntOrNull() ?: return ResponseEntity.status(401).build()
        if (principal.authorities.any { it.authority in setOf("ROLE_ANALYST", "ROLE_GUEST") }) {
            return ResponseEntity.status(403).build()
        }
        val profile = jdbc.queryForList("SELECT vk_user_id FROM viday.vk_profile WHERE user_id=?",
            Long::class.javaObjectType, userId).firstOrNull()
        return if (profile == null) ResponseEntity.notFound().build()
        else ResponseEntity.ok(mapOf("vkUserId" to profile))
    }

    @DeleteMapping("/api/users/me/vk-profile")
    fun unlink(@AuthenticationPrincipal principal: UserDetails?): ResponseEntity<Any> {
        val userId = principal?.username?.toIntOrNull() ?: return ResponseEntity.status(401).build()
        if (principal.authorities.any { it.authority in setOf("ROLE_ANALYST", "ROLE_GUEST") }) {
            return ResponseEntity.status(403).build()
        }
        jdbc.update("DELETE FROM viday.vk_profile WHERE user_id=?", userId)
        return ResponseEntity.noContent().build()
    }
}
