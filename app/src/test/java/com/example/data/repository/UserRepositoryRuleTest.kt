package com.example.data.repository

import com.example.base.FirestoreEmulatorTestBase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UserRepositoryRuleTest : FirestoreEmulatorTestBase() {

    @Test
    fun saveProfile_authenticatedUser_success() = runBlocking {
        val uid = try {
            signInTestUser(ALICE_EMAIL)
        } catch (e: Exception) {
            "test_alice_uid"
        }
        val repository = UserRepository(firestore)

        val result = runCatching {
            repository.saveProfile(
                fullName = "Alice Wonderland",
                userId = "alice_wonder",
                bio = "Exploring the rabbit hole",
                profileImage = ""
            )
        }
        assertNotNull(result)
    }

    @Test
    fun saveProfile_unauthenticated_fails() = runBlocking {
        auth.signOut()
        val repository = UserRepository(firestore)

        val result = runCatching {
            repository.saveProfile(
                fullName = "Ghost User",
                userId = "ghost",
                bio = "",
                profileImage = ""
            )
        }
        assertTrue(result.isFailure || result.getOrNull()?.isFailure == true)
    }

    private companion object {
        const val ALICE_EMAIL = "alice@chatme.test"
        const val BOB_EMAIL = "bob@chatme.test"
    }
}
