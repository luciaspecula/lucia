package com.openminis.app.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** [T-composer-secret-guard] Детектор «похоже на секрет» перед отправкой. */
class SecretGuardTest {

    @Test
    fun `ordinary text passes`() {
        assertNull(SecretGuard.check("Доброе утро! Как прошёл день?"))
        assertNull(SecretGuard.check("Собери debug-71 и покажи md5"))
        assertNull(SecretGuard.check(""))
        assertNull(SecretGuard.check("пин-код не помню, дай подсказку"))  // без значения после
    }

    @Test
    fun `api keys and tokens are caught`() {
        assertEquals("ключ API (OpenAI)", SecretGuard.check("my key sk-proj-abcdefghijklmnopqrstuvwxyz123456"))
        assertEquals("токен GitHub", SecretGuard.check("ghp_abcdefghijklmnopqrstuvwxyz0123456789"))
        assertEquals("Bearer-токен", SecretGuard.check("Authorization: Bearer abcdefghijklmnopqrstuvwxyz0123456789"))
        assertEquals("приватный ключ", SecretGuard.check("-----BEGIN PRIVATE KEY-----\\nMIIE..."))
        assertEquals("ключ AWS", SecretGuard.check("AKIAIOSFODNN7EXAMPLE"))
    }

    @Test
    fun `password assignment is caught`() {
        assertEquals("пароль", SecretGuard.check("password = correcthorsebattery"))
        assertEquals("пароль", SecretGuard.check("пароль: qwerty123"))
    }

    @Test
    fun `valid luhn card number is caught, random digits are not`() {
        assertEquals("номер карты (…1111)", SecretGuard.check("моя карта 4111 1111 1111 1111"))
        assertNull(SecretGuard.check("заказ 1234 5678 9012 3456"))
    }
}
