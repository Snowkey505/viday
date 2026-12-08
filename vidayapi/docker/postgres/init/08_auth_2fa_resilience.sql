-- =============================================================================
-- ЛР5 (устойчивость второго фактора).
--
-- Добавляет:
--   * viday.auth_preauth_session — непрозрачная сессия, полученная после
--     верного пароля, но ДО ввода кода. Позволяет не требовать пароль повторно
--     и не даёт атакующему аннулировать чужой код;
--   * viday.auth_code_registry — реестр выданных кодов. Гарантирует, что один
--     и тот же код не может быть использован дважды, даже если его время не
--     вышло и пользователь одновременно начал два входа;
--   * поля auth_challenge для капчи, мягкой блокировки сессии и привязки к
--     pre-auth сессии;
--   * purpose/session_hash в auth_captcha — капча для 2FA не пригодна для входа
--     по паролю и наоборот.
--
-- Открытые коды, ответы капчи и токены сессии в БД не хранятся: только их
-- хеши/отпечатки (SHA-256 / HMAC-SHA256).
-- =============================================================================
SET search_path TO viday, public;

ALTER TABLE viday.auth_challenge
    ADD COLUMN IF NOT EXISTS session_hash VARCHAR(64),
    ADD COLUMN IF NOT EXISTS captcha_required BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS soft_lock_until TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS captcha_cycles INTEGER NOT NULL DEFAULT 0;

CREATE INDEX IF NOT EXISTS idx_auth_challenge_session
    ON viday.auth_challenge (session_hash, purpose, created_at DESC)
    WHERE session_hash IS NOT NULL;

CREATE TABLE IF NOT EXISTS viday.auth_preauth_session (
    session_hash VARCHAR(64) PRIMARY KEY,
    user_id INTEGER NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    soft_lock_until TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    expires_at TIMESTAMPTZ NOT NULL,
    consumed_at TIMESTAMPTZ,
    CONSTRAINT fk_preauth_session_user FOREIGN KEY (user_id)
        REFERENCES viday."user"(id) ON DELETE CASCADE,
    CONSTRAINT chk_preauth_session_status
        CHECK (status IN ('ACTIVE', 'SUSPENDED', 'CONSUMED'))
);

CREATE INDEX IF NOT EXISTS idx_preauth_session_user
    ON viday.auth_preauth_session (user_id, created_at DESC);

ALTER TABLE viday.auth_captcha
    ADD COLUMN IF NOT EXISTS purpose VARCHAR(32) NOT NULL DEFAULT 'LOGIN_PASSWORD',
    ADD COLUMN IF NOT EXISTS session_hash VARCHAR(64);

CREATE INDEX IF NOT EXISTS idx_auth_captcha_session
    ON viday.auth_captcha (session_hash, purpose, created_at DESC)
    WHERE session_hash IS NOT NULL;

CREATE TABLE IF NOT EXISTS viday.auth_code_registry (
    fingerprint VARCHAR(64) PRIMARY KEY,
    user_id INTEGER NOT NULL,
    challenge_id UUID NOT NULL,
    purpose VARCHAR(32) NOT NULL,
    status VARCHAR(8) NOT NULL DEFAULT 'ACTIVE',
    used_at TIMESTAMPTZ,
    used_challenge_id UUID,
    expires_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_code_registry_user FOREIGN KEY (user_id)
        REFERENCES viday."user"(id) ON DELETE CASCADE,
    CONSTRAINT fk_code_registry_challenge FOREIGN KEY (challenge_id)
        REFERENCES viday.auth_challenge(id) ON DELETE CASCADE,
    CONSTRAINT chk_code_registry_status
        CHECK (status IN ('ACTIVE', 'USED', 'VOID'))
);

CREATE INDEX IF NOT EXISTS idx_code_registry_expiry ON viday.auth_code_registry (expires_at);
CREATE INDEX IF NOT EXISTS idx_code_registry_challenge ON viday.auth_code_registry (challenge_id);

-- Анонимные auth-эндпоинты работают под viday_auth: выдаём ему права на новые
-- таблицы и столбцы, не расширяя права остального приложения.
GRANT SELECT, INSERT, UPDATE, DELETE ON viday.auth_preauth_session TO viday_auth;
GRANT SELECT, INSERT, UPDATE, DELETE ON viday.auth_code_registry TO viday_auth;
GRANT SELECT, INSERT, UPDATE, DELETE ON viday.auth_preauth_session TO viday_admin;
GRANT SELECT, INSERT, UPDATE, DELETE ON viday.auth_code_registry TO viday_admin;
