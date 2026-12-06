package com.google.android.accessibility.talkback.actor.voicecommands

import org.junit.Assert.*
import org.junit.Test

class VoiceCommandContactsTest {
  @Test fun recipientAndBodyBoundariesNeedAnExplicitChoiceWhenAmbiguous() {
    val an = VoiceCommandContacts.Number(1, "An", "0901111111", true, true)
    val anMai = an.copy(contactId = 2, name = "An Mai", number = "0902222222")
    val all = listOf(an, anMai)
    assertNull(VoiceCommandContacts.findAtStart(all, "An mai đi học")!!.first.number)
    assertEquals("An", VoiceCommandContacts.findAtStart(all, "An rằng mai đi học")!!.first.number!!.name)
    assertEquals("mai đi học", VoiceCommandContacts.textAfterName("An mai đi học", "An"))
    val long = an.copy(name = "Một Hai Ba Bốn Năm Sáu Bảy")
    assertEquals("xin chào", VoiceCommandContacts.findAtStart(listOf(long), long.name + " xin chào")!!.second)
  }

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
