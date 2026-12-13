-- =============================================================================
-- ЛР5 (дополнение): CAPTCHA после 3 неверных паролей и повторная отправка
-- кода 2FA не чаще одного раза в минуту.
--
-- Изменения:
--   * auth_challenge.last_sent_at  — время последней отправки кода;
--   * auth_challenge.resend_count  — сколько раз код переотправляли;
--   * auth_captcha                 — одноразовые CAPTCHA, привязанные к username.
--
-- В auth_captcha хранится только BCrypt-хеш ответа. Картинка генерируется
-- приложением и клиенту отдаётся один раз; открытый ответ в БД не пишется.
-- =============================================================================
SET search_path TO viday, public;

ALTER TABLE viday.auth_challenge
    ADD COLUMN IF NOT EXISTS last_sent_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP;

ALTER TABLE viday.auth_challenge
    ADD COLUMN IF NOT EXISTS resend_count INTEGER NOT NULL DEFAULT 0;

DO $$ BEGIN
    ALTER TABLE viday.auth_challenge
        ADD CONSTRAINT chk_auth_challenge_resend_count CHECK (resend_count >= 0);
EXCEPTION WHEN duplicate_object THEN
    RAISE NOTICE 'Constraint chk_auth_challenge_resend_count already exists';
END $$;

CREATE TABLE IF NOT EXISTS viday.auth_captcha (
    id UUID PRIMARY KEY,
    username_normalized VARCHAR(50) NOT NULL,
    answer_hash VARCHAR(255) NOT NULL,
    attempts INTEGER NOT NULL DEFAULT 0,
    max_attempts INTEGER NOT NULL DEFAULT 3,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    consumed_at TIMESTAMP WITH TIME ZONE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_auth_captcha_attempts CHECK (attempts >= 0),
    CONSTRAINT chk_auth_captcha_max_attempts CHECK (max_attempts > 0)
);

CREATE INDEX IF NOT EXISTS idx_auth_captcha_username
    ON viday.auth_captcha (username_normalized, created_at DESC);

-- Минимальные права ограниченной auth-роли (см. 06_auth_lr5.sql).
GRANT SELECT, INSERT, UPDATE, DELETE ON viday.auth_captcha TO viday_auth;
GRANT SELECT, INSERT, UPDATE, DELETE ON viday.auth_captcha TO viday_admin;
