package com.google.android.accessibility.talkback.aitts

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CommunityVoiceClientTest {
  private lateinit var context: Context

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    CommunityVoiceClient.clearUploadedMapping(context, "custom_voice_1")
  }

  @Test
  fun validateDescriptionRejectsTooShortAndTooLong() {
    assertThrows(IOException::class.java) {
      CommunityVoiceClient.validateDescription("Quá ngắn")
    }
    assertThrows(IOException::class.java) {
      CommunityVoiceClient.validateDescription("   " + "a".repeat(49) + "   ")
    }
    assertThrows(IOException::class.java) {
      CommunityVoiceClient.validateDescription("a".repeat(501))
    }
    val valid = "a".repeat(50)
    assertEquals(valid, CommunityVoiceClient.validateDescription("  $valid  "))
  }

  @Test
  fun validateGenderAndRegionAcceptOnlyAllowedValues() {
    assertEquals("male", CommunityVoiceClient.validateGender("MALE"))
    assertEquals("female", CommunityVoiceClient.validateGender(" female "))
    assertThrows(IOException::class.java) { CommunityVoiceClient.validateGender("") }
    assertThrows(IOException::class.java) { CommunityVoiceClient.validateGender("other") }

    assertEquals("north", CommunityVoiceClient.validateRegion("North"))
    assertEquals("central", CommunityVoiceClient.validateRegion("central"))
    assertEquals("south", CommunityVoiceClient.validateRegion(" SOUTH "))
    assertThrows(IOException::class.java) { CommunityVoiceClient.validateRegion("") }
    assertThrows(IOException::class.java) { CommunityVoiceClient.validateRegion("west") }
  }

  @Test
  fun parseVoiceListReadsCommunityEntries() {
    val json = """
      {
        "voices": [
          {
            "id": "cv_123",
            "name": "Giọng Nam Miền Bắc",
            "gender": "male",
            "region": "north",
            "description": "Giọng đọc trầm ấm, rõ ràng, phù hợp đọc sách và tin tức hằng ngày.",
            "author_name": "Minh",
            "downloads": 42,
            "created_at": 1735776000,
            "is_owner": true
          },
          {
            "id": "",
            "name": "Invalid"
          }
        ]
      }
    """.trimIndent()
    val list = CommunityVoiceClient.parseVoiceList(json)
    assertEquals(1, list.size)
    val item = list[0]
    assertEquals("cv_123", item.id)
    assertEquals("Giọng Nam Miền Bắc", item.name)
    assertEquals("male", item.gender)
    assertEquals("north", item.region)
    assertEquals("Minh", item.authorName)
    assertEquals(42, item.downloads)
    assertTrue(item.isOwner)
  }

  @Test
  fun uploadedMappingStoresAndClearsServerId() {
    assertNull(CommunityVoiceClient.getUploadedServerId(context, "custom_voice_1"))
    CommunityVoiceClient.saveUploadedMapping(context, "custom_voice_1", "srv_999")
    assertEquals("srv_999", CommunityVoiceClient.getUploadedServerId(context, "custom_voice_1"))
    CommunityVoiceClient.clearUploadedMapping(context, "custom_voice_1")
    assertNull(CommunityVoiceClient.getUploadedServerId(context, "custom_voice_1"))
  }
}
