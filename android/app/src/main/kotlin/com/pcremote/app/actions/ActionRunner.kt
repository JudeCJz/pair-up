package com.pcremote.app.actions

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.pcremote.app.MainActivity
import com.pcremote.app.SpeakerService
import com.pcremote.app.data.Gallery
import com.pcremote.app.data.Macro
import com.pcremote.app.data.MacroStep
import com.pcremote.app.data.Macros
import com.pcremote.app.data.Transfers
import com.pcremote.app.data.Vk
import com.pcremote.app.net.Proto
import com.pcremote.app.net.Streams
import com.pcremote.app.net.SystemAction
import com.pcremote.app.net.Wol
import com.pcremote.app.widget.ClipActivity
import com.pcremote.app.widget.PowerConfirmActivity

/**
 * Runs a [PcAction] from anywhere: a widget receiver's background thread, a tile, or the app.
 *
 * Two entry points:
 * - [run]: blocking, call OFF the main thread. Returns a short message for a toast, or null
 *   for a silent success (key taps).
 * - [activityIntent]: for actions where [needsActivity] is true (clipboard, confirm dialogs,
 *   fingerprint, opening the app). Wrap it in `PendingIntent.getActivity(..., FLAG_IMMUTABLE)`.
 *   Each returned Intent already carries a distinct data URI or action, so PendingIntents for
 *   different actions never replace each other; still use a distinct requestCode per widget slot.
 *
 * [EXTRA_OPEN] / [OPEN_TASKS]: TASK_MANAGER opens MainActivity with `putExtra("open", "tasks")`
 * (action [ACTION_OPEN_TASKS]); the task-manager screen reads it in onCreate / onNewIntent.
 */
object ActionRunner {
  /** MainActivity extra naming a screen to open. */
  const val EXTRA_OPEN = "open"
  /** Value of [EXTRA_OPEN] for the PC task manager screen. */
  const val OPEN_TASKS = "tasks"
  /** Intent action used for the task-manager intent (keeps it distinct from "open app"). */
  const val ACTION_OPEN_TASKS = "com.pcremote.app.OPEN_TASKS"

  /** Pause between macro steps on the live link, which resends lost packets on its own timer: keeps steps in order. */
  private const val LIVE_STEP_GAP_MS = 40L

  private val needsUi = setOf(
    PcAction.CLIP_TO_PC, PcAction.CLIP_FROM_PC,
    PcAction.SLEEP, PcAction.RESTART, PcAction.SHUTDOWN, PcAction.SIGN_OUT,
    PcAction.TASK_MANAGER, PcAction.OPEN_APP,
  )

  /** True when [action] must run through [activityIntent] (a visible Activity). */
  fun needsActivity(context: Context, action: PcAction, macroId: String? = null): Boolean =
    action in needsUi || (action == PcAction.MACRO && macroId != null && Macros.get(context, macroId)?.locked == true)

  fun needsActivity(action: PcAction): Boolean = action in needsUi

  /** The Activity to start for [action], or null when it runs without one (use [run]). */
  fun activityIntent(context: Context, action: PcAction, macroId: String? = null): Intent? = when (action) {
    PcAction.CLIP_TO_PC, PcAction.CLIP_FROM_PC -> {
      val toPc = action == PcAction.CLIP_TO_PC
      Intent(context, ClipActivity::class.java).putExtra("toPc", toPc)
        .setData(Uri.parse("pcremote://clip/$toPc"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
    }
    PcAction.SLEEP, PcAction.RESTART, PcAction.SHUTDOWN -> {
      val a = systemAction(action)
      Intent(context, PowerConfirmActivity::class.java).putExtra("action", a)
        .setData(Uri.parse("pcremote://power/$a"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY)
    }
    // PowerConfirmActivity words every other action as "Shut down", so sign out has its own dialog.
    PcAction.SIGN_OUT -> ConfirmActivity.intent(context, SystemAction.SIGN_OUT)
    PcAction.TASK_MANAGER -> Intent(context, MainActivity::class.java)
      .setAction(ACTION_OPEN_TASKS)
      .putExtra(EXTRA_OPEN, OPEN_TASKS)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    PcAction.OPEN_APP -> Intent(context, MainActivity::class.java)
      .setAction(Intent.ACTION_MAIN)
      .addCategory(Intent.CATEGORY_LAUNCHER)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
    PcAction.MACRO -> if (macroId != null) {
      Intent(context, com.pcremote.app.widget.MacroAuthActivity::class.java)
        .putExtra("macroId", macroId)
        .setData(Uri.parse("pcremote://macro_auth/$macroId"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
    } else null
    else -> null
  }

  /**
   * Runs [action] (blocking; OFF the main thread). [macroId] is used by [PcAction.MACRO].
   * Actions that need an Activity are started with [activityIntent] (works while the app is
   * in front; from the background Android may block it, so widgets should use PendingIntents).
   * Never throws. May block for the macro's total wait time.
   */
  fun run(context: Context, action: PcAction, macroId: String? = null): String? {
    val ctx = context.applicationContext
    if (needsActivity(ctx, action, macroId)) {
      val i = activityIntent(ctx, action, macroId) ?: return null
      return runCatching { ctx.startActivity(i); null }.getOrElse { "Open PC Remote to do that" }
    }
    return runDirect(ctx, action, macroId)
  }

  fun runDirect(context: Context, action: PcAction, macroId: String? = null): String? {
    val ctx = context.applicationContext
    // Wake-on-LAN and the phone speaker work without (or before) a reachable PC.
    if (action != PcAction.WAKE_PC && action != PcAction.SPEAKER_TOGGLE && !PcLink.paired()) return "Pair with a PC first"
    return try {
      runInner(ctx, action, macroId)
    } catch (e: Streams.NotPaired) {
      "Pair with a PC first"
    } catch (e: InterruptedException) {
      Thread.currentThread().interrupt()
      null
    } catch (e: Exception) {
      "Can't reach the PC"
    }
  }

  private fun runInner(ctx: Context, action: PcAction, macroId: String?): String? {
    fun tap(vk: Int) = if (PcLink.tap(ctx, vk)) null else "Can't reach the PC"
    fun power(a: Int, done: String): String {
      // Only the live link knows the PC's switches; OneShot can't tell "ignored" from "done".
      val live = PcLink.live()
      if (live != null && a != SystemAction.LOCK && a != SystemAction.DISPLAY_OFF &&
        live.caps.value and Proto.CAP_POWER == 0
      ) return "Turn on power controls in the PC's tray menu"
      return if (PcLink.system(ctx, a)) done else "Can't reach the PC"
    }
    return when (action) {
      PcAction.SCREENSHOT -> {
        Gallery.savePng(ctx, Gallery.pngName("PC"), Streams.screenshot(ctx))
        "Screenshot saved in ${Gallery.FOLDER}"
      }
      PcAction.LOCK -> power(SystemAction.LOCK, "PC locked")
      PcAction.SCREEN_OFF -> power(SystemAction.DISPLAY_OFF, "Screen off")
      PcAction.SLEEP -> power(SystemAction.SLEEP, "Sleep: sent")
      PcAction.RESTART -> power(SystemAction.RESTART, "Restart: sent")
      PcAction.SHUTDOWN -> power(SystemAction.SHUTDOWN, "Shut down: sent")
      PcAction.SIGN_OUT -> power(SystemAction.SIGN_OUT, "Sign out: sent")
      PcAction.CANCEL_SHUTDOWN -> power(SystemAction.CANCEL_SHUTDOWN, "Shutdown cancelled")
      PcAction.VOLUME_UP -> tap(Vk.VOL_UP)
      PcAction.VOLUME_DOWN -> tap(Vk.VOL_DOWN)
      PcAction.MUTE -> tap(Vk.VOL_MUTE)
      PcAction.PLAY_PAUSE -> tap(Vk.PLAY_PAUSE)
      PcAction.NEXT_TRACK -> tap(Vk.NEXT_TRACK)
      PcAction.PREV_TRACK -> tap(Vk.PREV_TRACK)
      PcAction.SLIDE_NEXT -> tap(Vk.RIGHT)
      PcAction.SLIDE_PREV -> tap(Vk.LEFT)
      PcAction.WAKE_PC -> Wol.wake(ctx)
      PcAction.SPEAKER_TOGGLE -> if (SpeakerService.isOn) {
        SpeakerService.stop(ctx)
        "PC sound off"
      } else {
        SpeakerService.start(ctx)
        "PC sound on this phone"
      }
      PcAction.MACRO -> {
        val m = macroId?.let { Macros.get(ctx, it) } ?: return "That macro was deleted"
        runMacro(ctx, m)
      }
      PcAction.CLIP_TO_PC, PcAction.CLIP_FROM_PC, PcAction.TASK_MANAGER, PcAction.OPEN_APP -> null
    }
  }

  /**
   * Runs [macro]'s steps in order (blocking). Uses the live link when it is online, else
   * OneShot per step (waits for each ACK, so order is exact). Stops at the first step the PC
   * doesn't confirm. Returns the message to show.
   */
  fun runMacro(context: Context, macro: Macro): String {
    val ctx = context.applicationContext
    if (macro.steps.isEmpty()) return "${macro.name} has no steps yet"
    if (!PcLink.paired()) return "Pair with a PC first"
    return try {
      for ((i, step) in macro.steps.withIndex()) {
        val live = PcLink.live() != null
        val ok = when (step) {
          is MacroStep.Text -> PcLink.text(ctx, step.text)
          is MacroStep.Key -> PcLink.tap(ctx, step.vk)
          is MacroStep.Combo -> PcLink.combo(ctx, step.vks)
          is MacroStep.Wait -> { Thread.sleep(step.ms.coerceIn(0, Macros.MAX_WAIT_MS).toLong()); true }
          is MacroStep.OpenUrl -> Streams.openUrl(ctx, step.url)
          is MacroStep.RunCmd -> Streams.runCommand(ctx, step.cmd)
          is MacroStep.LaunchApp -> Streams.launchApp(ctx, step.path, step.args)
          is MacroStep.PcAct -> {
            val act = PcAction.entries.firstOrNull { it.name == step.actionName }
            if (act != null) runDirect(ctx, act) != "Can't reach the PC" else false
          }
        }
        if (!ok) return "Can't reach the PC (stopped at step ${i + 1})"
        // The live link sends and resends on its own thread; a short gap keeps a lost-then-resent
        // packet from landing after the next step (the PC drops "older" repeats of the same key).
        if (live && step !is MacroStep.Wait && macro.steps.getOrNull(i + 1) !is MacroStep.Wait) Thread.sleep(LIVE_STEP_GAP_MS)
      }
      "Ran ${macro.name}"
    } catch (e: InterruptedException) {
      Thread.currentThread().interrupt()
      "${macro.name} stopped"
    } catch (e: Exception) {
      "Can't reach the PC"
    }
  }

  private fun systemAction(a: PcAction) = when (a) {
    PcAction.SLEEP -> SystemAction.SLEEP
    PcAction.RESTART -> SystemAction.RESTART
    else -> SystemAction.SHUTDOWN
  }
}
