package io.github.bropines.tailscaled.admin.keys

import io.github.bropines.tailscaled.admin.api.ApiUser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AuthKeyFormTest {

    private val alice = ApiUser(id = "1", loginName = "alice@example.com")
    private val bob = ApiUser(id = "2", loginName = "bob@example.com")

    @Test
    fun tailscaleAllowsUntaggedKeyWithoutOwner() {
        val form = AuthKeyForm(desc = "phone")
        val req = form.request(scoped = false, needsOwner = false)
        assertNotNull(req)
        assertNull(req?.user)
        assertEquals(emptyList<String>(), req?.tags)
    }

    @Test
    fun headscaleRequiresOwnerForUntaggedKey() {
        val form = AuthKeyForm(desc = "phone")
        assertNull(form.request(scoped = false, needsOwner = true, users = listOf(alice, bob)))

        form.userId = alice.id
        val req = form.request(scoped = false, needsOwner = true, users = listOf(alice, bob))
        assertNotNull(req)
        assertEquals(alice.id, req?.user)
        assertEquals(emptyList<String>(), req?.tags)
    }

    @Test
    fun headscaleRejectsStaleOwnerId() {
        val form = AuthKeyForm(userId = "999")
        assertNull(form.request(scoped = false, needsOwner = true, users = listOf(alice, bob)))
    }

    @Test
    fun headscaleOmitsOwnerWhenKeyHasTags() {
        val pickedForm = AuthKeyForm(picked = listOf("tag:server"), userId = alice.id)
        val pickedReq = pickedForm.request(scoped = false, needsOwner = true, users = listOf(alice, bob))
        assertNotNull(pickedReq)
        assertNull(pickedReq?.user)
        assertEquals(listOf("tag:server"), pickedReq?.tags)

        val typedForm = AuthKeyForm(typed = "server")
        val typedReq = typedForm.request(scoped = false, needsOwner = true, users = listOf(alice, bob))
        assertNotNull(typedReq)
        assertNull(typedReq?.user)
        assertEquals(listOf("tag:server"), typedReq?.tags)
    }

    @Test
    fun syncOwnerAutoSelectsSingleUserAndClearsStaleSelection() {
        val form = AuthKeyForm()
        form.syncOwner(listOf(alice, bob))
        assertNull("multiple users should not auto-select", form.userId)

        form.syncOwner(listOf(alice))
        assertEquals(alice.id, form.userId)

        form.syncOwner(listOf(alice, bob))
        assertEquals("valid selection stays when more users load", alice.id, form.userId)

        form.syncOwner(listOf(bob))
        assertEquals("stale selection switches to sole remaining user", bob.id, form.userId)

        form.userId = "deleted"
        form.syncOwner(listOf(alice, bob))
        assertNull("stale selection clears when multiple users remain", form.userId)
    }

    @Test
    fun scopedOAuthClientStillRequiresTagsEvenWithOwner() {
        val form = AuthKeyForm(userId = alice.id)
        assertNull(form.request(scoped = true, needsOwner = true, users = listOf(alice)))

        form.picked = listOf("tag:ci")
        val req = form.request(scoped = true, needsOwner = true, users = listOf(alice))
        assertNotNull(req)
        assertNull(req?.user)
        assertEquals(listOf("tag:ci"), req?.tags)
    }

    @Test
    fun invalidFieldsStillBlockRequest() {
        val form = AuthKeyForm(desc = "bad_name!", userId = alice.id)
        assertNull(form.request(scoped = false, needsOwner = true, users = listOf(alice)))

        form.desc = "good-name"
        form.typed = "tag:bad!"
        assertNull(form.request(scoped = false, needsOwner = true, users = listOf(alice)))

        form.typed = ""
        form.preset = ExpiryPreset.CUSTOM
        form.customDays = "0"
        assertNull(form.request(scoped = false, needsOwner = true, users = listOf(alice)))
    }
}
