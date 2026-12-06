package com.google.android.accessibility.talkback.actor.voicecommands

import org.junit.Assert.*
import org.junit.Test

class VoiceCommandContactsTest {
  @Test fun differentPeopleWithTheSameNameRequireSelection() {
    val first = VoiceCommandContacts.Number(1, "Ngọc Nhi", "0901111111", true, true)
    val second = VoiceCommandContacts.Number(2, "Ngọc Nhi", "0902222222", true, true)
    val found = VoiceCommandContacts.find(listOf(first, second), "Ngọc Nhi")
    assertNull(found.number)
    assertEquals(2, found.names.size)
    assertEquals("0902222222", VoiceCommandContacts.find(listOf(first, second), "Ngọc Nhi · 0902222222").number!!.number)
    assertNull(VoiceCommandContacts.findAtStart(listOf(first, second), "Ngọc Nhi rằng xin chào")!!.first.number)
  }

  @Test fun duplicateAccountsForTheSameNumberRemainOneChoice() {
    val first = VoiceCommandContacts.Number(1, "Lan", "0901111111", true, true)
    val second = first.copy(contactId = 2)
    assertNotNull(VoiceCommandContacts.find(listOf(first, second), "Lan").number)
  }
}
