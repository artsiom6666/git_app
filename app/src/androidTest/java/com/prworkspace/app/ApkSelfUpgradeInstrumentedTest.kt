package com.prworkspace.app

import android.content.Intent
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.prworkspace.app.core.update.ApkInstaller
import com.prworkspace.app.core.update.PackageInstallerEvents
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ApkSelfUpgradeInstrumentedTest {

    @Test
    fun commitVersionCode2Session() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val externalDir = context.getExternalFilesDir(null) ?: throw IllegalStateException("External files dir null")
        val runManual = androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("runManualUpgrade") == "true"
        org.junit.Assume.assumeTrue("Manual staged upgrade test — run only with -e runManualUpgrade true after pushing incoming_v2.apk", runManual)
        val staged = File(externalDir, "incoming_v2.apk")
        assertTrue("Staged v2 APK missing", staged.isFile && staged.length() > 0L)

        val sentinel = File(context.filesDir, "upgrade_sentinel.txt")
        sentinel.writeText("workspace-cache-preserved", Charsets.UTF_8)
        val eventLog = File(context.filesDir, "install_events.log")
        eventLog.writeText("START\n")

        val localApk = File(context.filesDir, "incoming_v2_local.apk")
        staged.copyTo(localApk, overwrite = true)

        // Launch MainActivity so a real foreground Activity window exists during the flow.
        val scenario = androidx.test.core.app.ActivityScenario.launch(MainActivity::class.java)
        Thread.sleep(1000)

        val channel = Channel<String>(Channel.UNLIMITED)
        val job = launch {
            PackageInstallerEvents.events.collect { e ->
                channel.send("${e.statusCode}|${e.isSuccess}|${e.isPendingUserAction}|${e.message}")
            }
        }

        val installer = ApkInstaller(context)
        installer.installViaSession(localApk)
        eventLog.appendText("SESSION_COMMITTED\n")

        val pm = context.packageManager
        val deadline = System.currentTimeMillis() + 80_000L
        while (System.currentTimeMillis() < deadline) {
            withTimeoutOrNull(500) { channel.receive() }?.let { line ->
                eventLog.appendText("EVENT $line\n")
            }
            val vc = try {
                if (android.os.Build.VERSION.SDK_INT >= 28) pm.getPackageInfo(context.packageName, 0).longVersionCode
                else @Suppress("DEPRECATION") pm.getPackageInfo(context.packageName, 0).versionCode.toLong()
            } catch (_: Exception) { -1L }
            if (vc >= 2L) {
                eventLog.appendText("OBSERVED_VERSION_CODE=$vc\n")
                break
            }
        }
        job.cancel()
        scenario.close()
    }

    @Test
    fun unknownSourcesSettingsIntentResolvesOnDevice() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:${context.packageName}"))
        assertTrue(context.packageManager.resolveActivity(intent, 0) != null)
    }
}
