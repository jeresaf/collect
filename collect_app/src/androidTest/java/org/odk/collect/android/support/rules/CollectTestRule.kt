package org.odk.collect.android.support.rules

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.odk.collect.android.external.AndroidShortcutsActivity
import org.odk.collect.android.support.ActivityHelpers.getLaunchIntent
import org.odk.collect.android.support.StubOpenRosaServer
import org.odk.collect.android.support.pages.FirstLaunchPage
import org.odk.collect.android.support.pages.MainMenuPage
import org.odk.collect.android.support.pages.Page
import org.odk.collect.android.support.pages.ShortcutsPage
import org.odk.collect.androidtest.ActivityScenarioLauncherRule
import java.util.function.Consumer

class CollectTestRule @JvmOverloads constructor(
    private val useDemoProject: Boolean = true,
    private val awaitFirstLaunchWindowFocus: Boolean = false
) : ActivityScenarioLauncherRule() {

    override fun before() {
        super.before()

        val firstLaunchPage = if (awaitFirstLaunchWindowFocus) {
            launch<Activity>(getLaunchIntent())
            awaitFocusedResumedActivity()
            FirstLaunchPage().assertOnPage()
        } else {
            launch(getLaunchIntent(), FirstLaunchPage()).assertOnPage()
        }

        if (useDemoProject) {
            firstLaunchPage.clickTryCollect()
        }
    }

    // Opt-in for cold-start connected tests. Observe the actual resumed window
    // on the main thread; do not retry Espresso assertions or relaunch the app.
    private fun awaitFocusedResumedActivity() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val deadline = SystemClock.elapsedRealtime() + 20_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            var focused = false
            instrumentation.runOnMainSync {
                focused = ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(Stage.RESUMED)
                    .any { it.packageName == instrumentation.targetContext.packageName && it.hasWindowFocus() }
            }
            if (focused) {
                return
            }
            SystemClock.sleep(100)
        }
        throw AssertionError("First-launch activity did not acquire window focus")
    }

    fun startAtMainMenu() = MainMenuPage()

    fun startAtFirstLaunch() = FirstLaunchPage()

    @JvmOverloads
    fun withProject(testServer: StubOpenRosaServer, matchExactly: Boolean = false): MainMenuPage {
        return withProject(testServer.url, matchExactly)
    }

    @JvmOverloads
    fun withProject(serverUrl: String, matchExactly: Boolean = false): MainMenuPage {
        return if (matchExactly) {
            startAtFirstLaunch()
                .clickManuallyEnterProjectDetails()
                .inputUrl(serverUrl)
                .addProject()
                .enableMatchExactly()
                .clickFillBlankForm()
                .clickRefresh()
                .pressBack(MainMenuPage())
        } else {
            startAtFirstLaunch()
                .clickManuallyEnterProjectDetails()
                .inputUrl(serverUrl)
                .addProject()
        }
    }

    fun withProject(testServer: StubOpenRosaServer, vararg formFiles: String): MainMenuPage {
        val mainMenuPage = startAtFirstLaunch()
            .clickManuallyEnterProjectDetails()
            .inputUrl(testServer.url)
            .addProject()

        return if (formFiles.isNotEmpty()) {
            formFiles.fold(mainMenuPage) { page, formFile -> page.copyForm(formFile, testServer.hostName) }
        } else {
            mainMenuPage
        }
    }

    fun launchShortcuts(): ShortcutsPage {
        val scenario = launchForResult(AndroidShortcutsActivity::class.java)
        return ShortcutsPage(scenario).assertOnPage()
    }

    fun <D : Page<D>> relaunch(destination: D): D {
        return launch(getLaunchIntent(), destination)
    }

    fun <T : Page<T>> launch(intent: Intent, destination: T): T {
        launch<Activity>(intent)
        return destination.assertOnPage()
    }

    fun <T : Page<T>> launchForResult(
        intent: Intent,
        destination: T,
        actions: Consumer<T>
    ): Instrumentation.ActivityResult {
        val scenario = launchForResult<Activity>(intent)
        destination.async().assertOnPage()
        actions.accept(destination)
        return scenario.result
    }
}
