package com.pairup.app.ui

import com.pairup.app.data.Prefs
import com.pairup.app.ui.screens.FilesNav
import org.junit.Assert.assertEquals
import org.junit.Test

class MainTabsTest {
  @Test fun atMostFiveKnownTabsAndNeverNone() {
    assertEquals(listOf("mixer", "files"), Prefs.normalizeTabs(listOf("mixer", "gone", "files", "mixer", "more")))
    assertEquals(Prefs.MAX_TABS, Prefs.normalizeTabs(Prefs.MORE_ITEMS_DEFAULT).size)
    assertEquals(Prefs.MAIN_TABS_DEFAULT, Prefs.normalizeTabs(emptyList()))
    assertEquals(Prefs.MORE_ITEMS_DEFAULT.toSet(), Prefs.MORE_ITEM_LABELS.keys)
  }

  @Test fun aFoundFolderLeadsUpThroughItsParents() {
    FilesNav.show("C:\\Users\\me")
    assertEquals(listOf("", "C:\\", "C:\\Users", "C:\\Users\\me"), FilesNav.stack)
    FilesNav.show("D:\\")
    assertEquals(listOf("", "D:\\"), FilesNav.stack)
    FilesNav.show("\\\\nas\\share")
    assertEquals(listOf("", "\\\\nas\\share"), FilesNav.stack)
    FilesNav.show("")
    assertEquals(listOf(""), FilesNav.stack)
  }
}
