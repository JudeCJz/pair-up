---
name: pairup-tabs-widgets
description: Pair Up Android app - the main tabs the user chooses, page headers, the floating bar, and the home screen widgets. Use when adding a page, tool or widget or changing navigation.
---

# Pair Up: tabs, pages and widgets

## Tabs
- `Prefs.mainTabs`: 1 to 5 keys of `MORE_ITEM_LABELS`; More is always last and shows all others. `ui/MainTabs.kt` has the bar
  (`TabBar`), the chooser (`MainTabsScreen`) and `PageContent` (key -> page).
- `gamepad`, `screenshot` and `pc_camera` have no page: their button in the bar starts them (`LAUNCH_TOOLS`).
- Open anything from anywhere with `AppNav.open(Go.Page(key))`: `openPage` in `AppRoot.kt` finds out where it is now.
- The same page can be a tab, in the More tab's place (`MoreNav.page`) or full screen (`FULL_PAGES`).

## Page header
- `LocalPageBar.current` holds title, back arrow and floating actions of this page. Never write to a shared object: during a
  swipe two pages are on screen.
- A tab has no way back: use `pageBar.leave(onBack)` for the arrow and `LeaveHandler(onBack)` for system back.
  Pages with their own title row use `PageBack` and `PageTitle`.

## Widgets
- `AirWidget` (opens `AirPadActivity`; widgets get no held finger and no sensors), `PageWidgets.kt` (one button, opens a page:
  `ExtraScreens.handleIntent`), `SpeakerWidget`, `ActionsWidget`. The look of `SpeakerWidget` must not change.
- `FilesWidget.pin` adds one for a folder: Android answers with the new widget's id in a mutable PendingIntent.
- A new widget needs: receiver in the manifest, `res/xml/*_info.xml`, layout, description string, `Widgets.updateAll`.

## Verify
`gradlew :app:testDebugUnitTest :app:assembleRelease`; on a phone: put a tool in the bar, swipe through all tabs (titles must
match), open the same tool from the search, take it out again, add the widgets.
