package app.stormlight.android

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.content.pm.PackageInfoCompat
import app.stormlight.update.UpdateInstaller
import app.stormlight.update.UpdateOffer
import app.stormlight.update.UpdateSource
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Updates an Android version of the app through Android's own installer. The viewer allows it once, in Android's
 * settings. After that, Android 12 and newer let an app update itself without asking again; older ones, and any
 * maker's Android that decides otherwise, show their own question each time. Android closes the app to update it and
 * doesn't let it open itself again.
 */
class AppInstaller(private val activity: Activity) : UpdateInstaller {
  override val folder = File(activity.cacheDir, "updates")
  override val after = "StormLight closes to update. Open it again afterwards."

  override fun obstacle(): String? {
    if (activity.packageManager.canRequestPackageInstalls()) return null
    val mine = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}"))
    return try {
      activity.startActivity(mine)
      "Allow StormLight to install its updates, then come back and press Update again."
    } catch (_: ActivityNotFoundException) {
      byHand("This device doesn't let apps update themselves.")
    } catch (_: SecurityException) {
      byHand("This device doesn't let apps update themselves.")
    }
  }

  override suspend fun install(file: File, offer: UpdateOffer): String? {
    try {
      withContext(Dispatchers.IO) { problem(file, offer) }?.let { return it }
      return hand(file)
    } catch (e: IOException) {
      return "The update couldn't be handed to Android: ${e.message}"
    } catch (e: SecurityException) {
      return byHand("Android wouldn't let StormLight update itself.")
    }
  }

  /** Android checks all this too, but says no in fewer words. */
  private fun problem(file: File, offer: UpdateOffer): String? {
    val packages = activity.packageManager
    val now = packages.getPackageInfo(activity.packageName, SIGNERS)
    val new = packages.getPackageArchiveInfo(file.path, SIGNERS) ?: return "The download isn't an app Android can read."
    return when {
      new.packageName != activity.packageName || new.versionName != offer.version.toString() -> "The download is another app, so it was thrown away."
      PackageInfoCompat.getLongVersionCode(new) < PackageInfoCompat.getLongVersionCode(now) -> "The download is older than this version, so it was thrown away."
      signers(new).let { it.isEmpty() || it != signers(now) } ->
          byHand("This version was signed with another key, so Android can't put it over this one: remove StormLight first, then install it.")
      else -> null
    }
  }

  private fun signers(info: PackageInfo): Set<String> =
      info.signingInfo?.apkContentsSigners.orEmpty().map { it.toCharsString() }.toSet()

  /** Gives [file] to Android and waits for its answer. If it says yes, the app is closed before it's heard. */
  private suspend fun hand(file: File): String? {
    val installer = activity.packageManager.packageInstaller
    // One left from a try that was broken off would keep its copy of the file.
    installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
    val answer = CompletableDeferred<String?>()
    val action = "${activity.packageName}.UPDATE_ANSWER"
    val receiver = object : BroadcastReceiver() {
      override fun onReceive(context: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
          PackageInstaller.STATUS_PENDING_USER_ACTION -> {
            val question = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
            try {
              activity.startActivity(question ?: throw ActivityNotFoundException())
            } catch (_: ActivityNotFoundException) {
              answer.complete(byHand("This device couldn't show Android's question about the update."))
            }
          }
          PackageInstaller.STATUS_SUCCESS -> answer.complete(null)
          PackageInstaller.STATUS_FAILURE_ABORTED -> answer.complete("The update was cancelled.")
          PackageInstaller.STATUS_FAILURE_STORAGE -> answer.complete("There isn't enough free space to install it.")
          PackageInstaller.STATUS_FAILURE_BLOCKED -> answer.complete(byHand("This device blocked the update."))
          else ->
              answer.complete("Android couldn't install it: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "error $status"}")
        }
      }
    }
    ContextCompat.registerReceiver(activity, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
    var session = -1
    try {
      val params =
          PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(activity.packageName)
            setSize(file.length())
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
          }
      withContext(Dispatchers.IO) {
        session = installer.createSession(params)
        installer.openSession(session).use { open ->
          open.openWrite("app.apk", 0, file.length()).use { to ->
            file.inputStream().use { it.copyTo(to, 256 * 1024) }
            open.fsync(to)
          }
          // Changeable, because Android writes its answer into it; it can only reach this app.
          val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
          open.commit(
              PendingIntent.getBroadcast(activity, session, Intent(action).setPackage(activity.packageName), flags).intentSender)
        }
      }
      return answer.await()
    } catch (e: Exception) {
      if (session >= 0) runCatching { installer.abandonSession(session) }
      throw e
    } finally {
      activity.unregisterReceiver(receiver)
    }
  }

  private fun byHand(why: String) = "$why It's at ${UpdateSource.PAGE}"

  private companion object {
    const val SIGNERS = PackageManager.GET_SIGNING_CERTIFICATES
  }
}
