package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.preferences.PreferencesRepository
import com.example.data.security.SecureVault
import com.example.domain.AccessKeyManager
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

  @Test
  fun `read string from context`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertEquals("MyCode Hub", appName)
  }

  @Test
  fun `secure vault merges encrypted state into single sealed binary and wipes on tampering`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val vault = SecureVault(context)
    vault.wipeVaultFile()

    val secretKey = AccessKeyManager.generateUserKey(3600L, "ClientTest")
    val payload = JSONObject().apply {
      put("secretKey", secretKey.key)
      put("note", "sensitive-config-merged")
    }
    vault.writeStateJson(payload)

    val vaultFile = File(context.noBackupFilesDir, ".sys_core.bin")
    assertTrue(vaultFile.exists())

    // Raw binary file must not leak plaintext key or field names
    val rawText = String(vaultFile.readBytes(), Charsets.ISO_8859_1)
    assertFalse(rawText.contains(secretKey.key))
    assertFalse(rawText.contains("sensitive-config-merged"))

    // Decrypted read restores exact values
    val restored = vault.readStateJson()
    assertEquals(secretKey.key, restored.getString("secretKey"))

    // Modifying a single ciphertext byte triggers HMAC/GCM failure & self-wipe
    val bytes = vaultFile.readBytes()
    bytes[bytes.size - 10] = (bytes[bytes.size - 10].toInt() xor 0xFF).toByte()
    vaultFile.writeBytes(bytes)

    val afterTamper = vault.readStateJson()
    assertEquals(0, afterTamper.length())
    assertFalse(vaultFile.exists())
  }

  @Test
  fun `preferences repository merges keys and profiles into single vault with zero plaintext files`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val repo = PreferencesRepository(context)
    repo.wipeAllInternalAppData()

    val record = AccessKeyManager.generateUserKey(durationSeconds = 0L, label = "VIP")
    repo.saveGeneratedKeyRecord(record)
    repo.markKeyRevokedLocally(record.keyId)

    val reloaded = PreferencesRepository(context).current()
    assertTrue(record.keyId in reloaded.revokedKeyIds)
    assertFalse(File(context.filesDir, "datastore").exists())
  }
}
