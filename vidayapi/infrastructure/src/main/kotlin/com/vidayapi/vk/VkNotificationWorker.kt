package com.vidayapi.vk

import com.vidayapi.security.RlsContext
import com.vidayapi.security.RlsContextHolder
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.scheduling.annotation.Scheduled

class VkNotificationWorker(private val jdbc: JdbcTemplate, private val client: VkMessagesClient) {
    private val log = LoggerFactory.getLogger(javaClass)
    private data class Job(val id: Int, val randomId: Int, val vkId: Long, val message: String, val attempts: Int)

    // One claim at a time; retry keeps the original random_id even after a timeout/restart.
    @Scheduled(fixedDelayString = "\${viday.vk.poll-delay-ms:350}")
    fun poll() = RlsContextHolder.withContext(RlsContext.ADMIN) {
        expireExhausted()
        val job = claim() ?: return@withContext
        if (!eligible(job.id)) {
            finish(job, "SKIPPED", "NO_LONGER_ELIGIBLE", null, 0)
            return@withContext
        }
        when (val result = client.send(job.vkId, job.randomId, job.message)) {
            is VkSendResult.Sent -> finish(job, "SENT", null, result.messageId, 0)
            is VkSendResult.Rejected -> reject(job, result)
        }
    }

    private fun expireExhausted() {
        jdbc.update("""UPDATE viday.vk_notification SET state='FAILED',error_code='LEASE_EXPIRED'
            WHERE state='SENDING' AND attempts>=5 AND next_attempt_at<=now()""")
    }

    private fun claim(): Job? = jdbc.query("""
        WITH due AS (SELECT id FROM viday.vk_notification
            WHERE state IN ('PENDING','SENDING') AND next_attempt_at<=now() AND attempts<5
            ORDER BY next_attempt_at,id LIMIT 1 FOR UPDATE SKIP LOCKED)
        UPDATE viday.vk_notification n SET state='SENDING', attempts=n.attempts+1,
            next_attempt_at=now()+interval '60 seconds' FROM due WHERE n.id=due.id
        RETURNING n.id,n.random_id,n.vk_user_id,n.message,n.attempts
    """.trimIndent(), RowMapper { rs, _ -> Job(rs.getInt(1), rs.getInt(2), rs.getLong(3), rs.getString(4), rs.getInt(5)) })
        .firstOrNull()

    private fun eligible(id: Int): Boolean = jdbc.queryForObject("""
        SELECT EXISTS (SELECT 1 FROM viday.vk_notification n
            JOIN viday.content c ON c.id=n.content_id
            JOIN viday.access_type a ON a.id=c.access_type_id
            JOIN viday.vk_profile p ON p.user_id=n.recipient_id AND p.vk_user_id=n.vk_user_id
            JOIN viday.user_follows f ON f.following_user_id=n.recipient_id AND f.followed_user_id=c.owner_id
            WHERE n.id=? AND a.name IN ('PUBLIC','FOLLOWERS'))
    """.trimIndent(), Boolean::class.java, id) == true

    private fun reject(job: Job, result: VkSendResult.Rejected) {
        val retry = result.retryable && job.attempts < 5
        finish(job, if (retry) "PENDING" else "FAILED", result.code, null,
            if (retry) 5 * (1 shl (job.attempts - 1)) else 0)
    }

    private fun finish(job: Job, state: String, code: String?, messageId: Long?, delay: Int) {
        jdbc.update("""UPDATE viday.vk_notification SET state=?, error_code=?, vk_message_id=?,
            next_attempt_at=now()+make_interval(secs => ?) WHERE id=? AND attempts=? AND state='SENDING'""",
            state, code, messageId, delay.toDouble(), job.id, job.attempts)
        log.info("VK notification id={} state={} code={}", job.id, state, code)
    }
}
