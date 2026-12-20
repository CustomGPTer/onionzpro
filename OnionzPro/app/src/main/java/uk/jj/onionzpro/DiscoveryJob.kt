// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.onionzpro

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import uk.jj.onionzpro.engine.BrowserEngine
import java.util.concurrent.Executors

class DiscoveryJob : JobService() {
    private data class Run(val parameters: JobParameters, val engine: BrowserEngine) {
        @Volatile var stopped = false
        @Volatile var crawler: DiscoveryCrawler? = null
    }

    private val app get() = application as OnionzApplication
    private val handler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var running: Run? = null

    override fun onStartJob(params: JobParameters): Boolean {
        if (running != null || activityVisible || !allowed(this) || !app.browserStorageAvailable ||
            !app.networkGuard.allowNetwork() || runCatching(app.vault::configured).getOrDefault(true) ||
            runCatching(app.vault::authLockConfigured).getOrDefault(true)) return false
        val prefs = preferences(this)
        if (!CrawlPreferences.backgroundPowerAllows(this, prefs)) {
            if (params.jobId == CONTINUE) continuation(this, 15 * 60_000L)
            return false
        }
        val engine = runCatching { BrowserEngine.get(this) }.getOrNull() ?: return false
        if (engine.scope() != BrowserEngine.Scope.OFF) return false
        val run = Run(params, engine)
        running = run
        active = this
        worker.execute {
            var incomplete = false
            try {
                val content = app.content
                val stored = content.readCrawl()
                val sources = if (stored == null && params.jobId == REFRESH)
                    content.enabledSources().map { it.substringBefore('?') } else emptyList()
                val checkpoint = stored ?: if (sources.isNotEmpty()) {
                    CrawlState.discover((sources + content.discoveredLinks(DISCOVERY_QUEUE_LIMIT).map { it.address.substringBefore('?') })
                        .distinct().take(DISCOVERY_QUEUE_LIMIT), CrawlPreferences.pageBudget(prefs), "", content.linkOnlySources().map { it.substringBefore('?') }.toSet())
                } else null
                if (checkpoint?.discovery == true && !checkpoint.exhaustedBudget() && !run.stopped && !activityVisible) {
                    val tuning = CrawlTuning.from(prefs)
                    val initial = content.prepareDiscovery(checkpoint, tuning)
                    handler.post {
                        if (running === run && !activityVisible && allowed(this) && app.networkGuard.allowNetwork()) {
                            engine.restoreBridges(runCatching(content::readBridges).getOrDefault(emptyArray()))
                            engine.retry()
                            engine.open(BrowserEngine.Scope.ONION)
                        }
                    }
                    val deadline = SystemClock.elapsedRealtime() + 115_000
                    while (!run.stopped && !activityVisible && !engine.ready() &&
                        SystemClock.elapsedRealtime() < deadline) Thread.sleep(200)
                    incomplete = true
                    if (!run.stopped && !activityVisible && engine.ready()) {
                        val crawler = DiscoveryCrawler(engine, content, tuning)
                        run.crawler = crawler
                        crawler.use {
                            if (!run.stopped && !activityVisible) {
                                val finished = it.crawl(initial, keepRunning = {
                                    !run.stopped && !activityVisible && CrawlPreferences.backgroundPowerAllows(this, prefs)
                                }) {}
                                incomplete = !finished.done() && !finished.exhaustedBudget() &&
                                    content.orderDiscovery(1, tuning.sitePages).isNotEmpty()
                                if (!run.stopped && finished.done()) {
                                    incomplete = false
                                }
                            }
                        }
                    }
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (_: Exception) {
                // The previously written checkpoint is the resume position.
            } finally {
                val retry = incomplete
                handler.post {
                    if (running === run) {
                        stop(run)
                        jobFinished(params, false)
                        if (retry && allowed(this) && !activityVisible) continuation(this, 15 * 60_000L)
                    }
                }
            }
        }
        return true
    }

    private fun stop(run: Run) {
        run.stopped = true
        run.crawler?.close()
        run.engine.pause()
        running = null
        if (active === this) active = null
        app.vault.lock()
    }

    override fun onStopJob(params: JobParameters): Boolean {
        val run = running ?: return false
        if (run.parameters.jobId != params.jobId) return false
        stop(run)
        return allowed(this) && !activityVisible
    }

    override fun onDestroy() {
        running?.let(::stop)
        worker.shutdownNow()
        super.onDestroy()
    }

    companion object {
        private const val CONTINUE = 33191
        private const val REFRESH = 33192
        private var active: DiscoveryJob? = null
        @Volatile private var activityVisible = false

        internal fun visible(value: Boolean) {
            activityVisible = value
            if (!value) return
            val service = active ?: return
            val run = service.running ?: return
            service.stop(run)
            service.jobFinished(run.parameters, false)
        }

        private fun preferences(context: Context) = context.getSharedPreferences("interface", Context.MODE_PRIVATE)

        internal fun allowed(context: Context) =
            preferences(context).getBoolean("backgroundCrawl", false) &&
                !preferences(context).getBoolean("appLock", false) &&
                !preferences(context).getBoolean("crawlManuallyPaused", false)

        private fun builder(context: Context, id: Int): JobInfo.Builder {
            val prefs = preferences(context)
            return JobInfo.Builder(id, ComponentName(context, DiscoveryJob::class.java))
                .setRequiredNetworkType(if (id == REFRESH || prefs.getBoolean("wifiOnly", false))
                    JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY)
                .setRequiresCharging(id == REFRESH || prefs.getBoolean("crawlCharging", false))
        }

        internal fun continuation(context: Context, delay: Long = 0) {
            if (!allowed(context)) return
            context.getSystemService(JobScheduler::class.java).schedule(
                builder(context, CONTINUE).setMinimumLatency(delay).build())
        }

        internal fun configure(context: Context) {
            val jobs = context.getSystemService(JobScheduler::class.java)
            if (!allowed(context)) jobs.cancel(CONTINUE)
            val days = preferences(context).getInt("crawlRefreshDays", 0)
            if (days <= 0 || !allowed(context)) jobs.cancel(REFRESH)
            else jobs.schedule(builder(context, REFRESH).setPersisted(true)
                .setPeriodic(days * 24 * 60 * 60_000L).build())
        }
    }
}
