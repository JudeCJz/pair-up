package com.pcremote.app.actions

import com.pcremote.app.R

/**
 * Every one-tap thing the app can do on the PC, shared by widgets, tiles and the app.
 *
 * - [id]: stable string, safe to store (widget configs, prefs). Never rename one.
 * - [label]: short button label (fits under a widget icon).
 * - [icon]: white 24dp vector `R.drawable.wic_*`.
 * - [title]: a slightly longer name for pickers and lists.
 *
 * Run with [ActionRunner.run] (blocking, off the main thread), or, when
 * [ActionRunner.needsActivity] is true, start [ActionRunner.activityIntent].
 */
enum class PcAction(val id: String, val label: String, val icon: Int, val title: String) {
  SCREENSHOT("screenshot", "Screenshot", R.drawable.wic_screenshot, "Screenshot to phone"),
  PC_PHOTO("pc_photo", "Camera", R.drawable.wic_camera, "PC camera photo"),
  LOCK("lock", "Lock", R.drawable.wic_lock, "Lock the PC"),
  SCREEN_OFF("screen_off", "Screen off", R.drawable.wic_screen, "Turn the PC screen off"),
  SLEEP("sleep", "Sleep", R.drawable.wic_sleep, "Sleep"),
  RESTART("restart", "Restart", R.drawable.wic_restart, "Restart"),
  SHUTDOWN("shutdown", "Shut down", R.drawable.wic_power, "Shut down"),
  CANCEL_SHUTDOWN("cancel_shutdown", "Cancel", R.drawable.wic_cancel, "Cancel shutdown or restart"),
  SIGN_OUT("sign_out", "Sign out", R.drawable.wic_sign_out, "Sign out of Windows"),
  VOLUME_UP("volume_up", "Vol +", R.drawable.wic_volume_up, "Volume up"),
  VOLUME_DOWN("volume_down", "Vol −", R.drawable.wic_volume_down, "Volume down"),
  MUTE("mute", "Mute", R.drawable.wic_mute, "Mute"),
  PLAY_PAUSE("play_pause", "Play", R.drawable.wic_play_pause, "Play / pause"),
  NEXT_TRACK("next_track", "Next", R.drawable.wic_next, "Next track"),
  PREV_TRACK("prev_track", "Previous", R.drawable.wic_prev, "Previous track"),
  WAKE_PC("wake_pc", "Wake", R.drawable.wic_wake, "Wake the PC"),
  UNLOCK_PC("unlock_pc", "Unlock", R.drawable.wic_unlock, "Unlock the PC"),
  CLIP_TO_PC("clip_to_pc", "To PC", R.drawable.wic_to_pc, "Clipboard to PC"),
  CLIP_FROM_PC("clip_from_pc", "From PC", R.drawable.wic_from_pc, "Clipboard from PC"),
  SPEAKER_TOGGLE("speaker", "Sound", R.drawable.wic_speaker_on, "Phone as speaker on / off"),
  SLIDE_NEXT("slide_next", "Next slide", R.drawable.wic_slide_next, "Next slide"),
  SLIDE_PREV("slide_prev", "Prev slide", R.drawable.wic_slide_prev, "Previous slide"),
  TASK_MANAGER("task_manager", "Tasks", R.drawable.wic_tasks, "PC task manager"),
  OPEN_APP("open_app", "Remote", R.drawable.wic_app, "Open PC Remote"),
  MACRO("macro", "Macro", R.drawable.wic_macro, "Run a macro"),
  ;

  companion object {
    /** The action stored under [id], or null (e.g. an id from a newer app version). */
    fun byId(id: String?): PcAction? = entries.firstOrNull { it.id == id }
  }
}
