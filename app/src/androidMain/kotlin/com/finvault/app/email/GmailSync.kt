package com.finvault.app.email

import android.content.Context
import android.util.Base64
import com.finvault.app.data.local.FinVaultDatabase
import com.finvault.app.data.repository.FinVaultRepository
import com.finvault.app.sms.SmsIngestion
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Reads bank / card transaction alert emails from Gmail (read-only) and feeds
 * them through the same parser, de-duplication and auto-posting as SMS.
 * Nothing leaves the device except the Gmail API calls themselves.
 */
object GmailSync {

    const val SCOPE = "https://www.googleapis.com/auth/gmail.readonly"
    private const val PREFS = "finvault_gmail"
    private const val KEY_CONNECTED = "connected"
    private const val KEY_LAST_SYNC = "last_sync_seconds"
    private const val KEY_NEEDS_RECONNECT = "needs_reconnect"
    private const val PAGE_SIZE = 250
    private const val PARALLEL_FETCHES = 10
    private const val RECENT_PAGE_SIZE = 50
    private const val KEY_LAST_RECENT = "last_recent_seconds"
    private const val KEY_BACKLOG_QUERY = "backlog_query"
    private const val KEY_BACKLOG_STARTED = "backlog_started_seconds"
    private const val KEY_PAGE_TOKEN = "page_token"

    /**
     * Whole mailbox (Inbox, archived, all labels and categories), excluding Spam
     * and Trash. No keyword filter: the parser decides what is a transaction, so
     * alerts worded differently (e.g. "NEFT credit", "salary deposited") aren't missed.
     */
    private const val QUERY = "in:anywhere -in:spam"

    val request: AuthorizationRequest =
        AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(SCOPE))).build()

    private const val KEY_LAST_ERROR = "last_error"
    private const val KEY_SYNC_VERSION = "sync_version"
    private const val SYNC_VERSION = 19
    private const val KEY_LAST_SCANNED = "last_scanned"
    private const val KEY_LAST_DETECTED = "last_detected"
    private const val KEY_TOTAL_SCANNED = "total_scanned"
    private const val KEY_LAST_RUN = "last_run_millis"

    data class Status(
        val connected: Boolean,
        val needsReconnect: Boolean,
        val lastRunMillis: Long,
        val lastScanned: Int,
        val lastDetected: Int,
        val totalScanned: Long,
        val lastError: String?,
        /** A multi-page sync is under way (it continues automatically). */
        val inProgress: Boolean = false
    )

    fun status(context: Context): Status {
        val p = prefs(context)
        return Status(
            connected = p.getBoolean(KEY_CONNECTED, false),
            needsReconnect = p.getBoolean(KEY_NEEDS_RECONNECT, false),
            lastRunMillis = p.getLong(KEY_LAST_RUN, 0L),
            lastScanned = p.getInt(KEY_LAST_SCANNED, 0),
            lastDetected = p.getInt(KEY_LAST_DETECTED, 0),
            totalScanned = p.getLong(KEY_TOTAL_SCANNED, 0L),
            lastError = p.getString(KEY_LAST_ERROR, null),
            inProgress = p.getString(KEY_BACKLOG_QUERY, null) != null
        )
    }

    fun prefsName() = PREFS

    fun recordError(context: Context, error: Throwable) {
        prefs(context).edit()
            .putString(KEY_LAST_ERROR, error.message ?: error.javaClass.simpleName)
            .putLong(KEY_LAST_RUN, System.currentTimeMillis())
            .apply()
    }

    fun isConnected(context: Context) = prefs(context).getBoolean(KEY_CONNECTED, false)
    fun needsReconnect(context: Context) = prefs(context).getBoolean(KEY_NEEDS_RECONNECT, false)
    fun lastSyncSeconds(context: Context) = prefs(context).getLong(KEY_LAST_SYNC, 0L)

    fun markConnected(context: Context) {
        prefs(context).edit().putBoolean(KEY_CONNECTED, true).putBoolean(KEY_NEEDS_RECONNECT, false).apply()
    }

    fun disconnect(context: Context) {
        prefs(context).edit().clear().apply()
    }

    /** Access token without UI, or null if the user has to approve again. */
    private suspend fun silentToken(context: Context): String? {
        val result: AuthorizationResult = Identity.getAuthorizationClient(context).authorize(request).await()
        if (result.hasResolution()) {
            prefs(context).edit().putBoolean(KEY_NEEDS_RECONNECT, true)
                .putString(KEY_LAST_ERROR, "Gmail permission expired. Tap Connect Gmail again.")
                .putLong(KEY_LAST_RUN, System.currentTimeMillis()).apply()
            return null
        }
        return result.accessToken
    }

    private val syncLock = Mutex()
    private val recentLock = Mutex()

    /** Outcome of one bounded run. [more] = the backlog isn't finished; run again. */
    data class RunResult(val stored: Int, val more: Boolean)

    /**
     * Syncs in pages and saves the position after every page, so a run that
     * Android stops continues where it left off. Keeps going until the backlog
     * is done or [budgetMillis] runs out.
     */
    suspend fun sync(context: Context, budgetMillis: Long = 8 * 60_000L): RunResult = syncLock.withLock {
        withContext(Dispatchers.IO) { syncLocked(context, budgetMillis) }
    }

    /**
     * Fast path for newly arrived mail: one small page of the latest messages,
     * independent of any backlog in progress. Used for near-instant detection.
     */
    suspend fun syncRecent(context: Context): Int = recentLock.withLock {
        withContext(Dispatchers.IO) {
            if (!isConnected(context)) return@withContext 0
            if (!com.finvault.app.finance.Activation.isChosen()) return@withContext 0
            val token = silentToken(context) ?: return@withContext 0
            val p = prefs(context)
            // A parser update must re-read mail the previous build skipped.
            // The recent window alone will not look back past the last sync.
            if (p.getInt(KEY_SYNC_VERSION, 1) < SYNC_VERSION) {
                GmailSyncWorker.syncNow(context)
            }
            val now = System.currentTimeMillis() / 1000
            val since = maxOf(p.getLong(KEY_LAST_RECENT, now - 2 * 86_400) - 3_600, trackingStartSeconds())
            val page = listPage(token, "$QUERY after:$since", null, RECENT_PAGE_SIZE)
            val database = FinVaultDatabase.getInstance()
            val (_, stored) = process(token, page.ids, database)
            if (stored > 0) FinVaultRepository(database).autoPostPendingSms()
            p.edit().putLong(KEY_LAST_RECENT, now).putLong(KEY_LAST_RUN, System.currentTimeMillis())
                .putBoolean(KEY_NEEDS_RECONNECT, false).remove(KEY_LAST_ERROR).apply()
            stored
        }
    }

    /** Mail is read only from activation on; earlier mail is never imported. */
    private fun trackingStartSeconds(): Long = com.finvault.app.finance.Activation.firstLaunchMillis() / 1000

    fun resetForTrackingStart(context: Context) {
        prefs(context).edit()
            .remove(KEY_LAST_SYNC)
            .remove(KEY_BACKLOG_QUERY)
            .remove(KEY_PAGE_TOKEN)
            .remove(KEY_LAST_RECENT)
            .apply()
    }

    private suspend fun process(token: String, ids: List<String>, database: FinVaultDatabase): Pair<Int, Int> {
        val mails = coroutineScope {
            ids.chunked(PARALLEL_FETCHES).flatMap { chunk ->
                chunk.map { id -> async { runCatching { getMessage(token, id) }.getOrNull() } }.awaitAll()
            }.filterNotNull()
        }
        var detected = 0
        var stored = 0
        val repository = FinVaultRepository(database)
        mails.forEach { message ->
            val observation = SmsIngestion.buildObservation(
                sender = message.sender, body = message.text, receivedAt = message.receivedAt
            )
            repository.captureStatement(message.sender, message.text, message.receivedAt, isTransaction = observation != null)
            if (observation == null) return@forEach
            detected++
            if (SmsIngestion.insertIfNew(database, observation, message.text)) stored++
        }
        return detected to stored
    }

    private suspend fun syncLocked(context: Context, budgetMillis: Long): RunResult {
        if (!isConnected(context)) return RunResult(0, false)
        if (!com.finvault.app.finance.Activation.isChosen()) return RunResult(0, false)
        val token = silentToken(context) ?: return RunResult(0, false)
        val database = FinVaultDatabase.getInstance()
        val p = prefs(context)
        val deadline = System.currentTimeMillis() + budgetMillis

        // Parser / query changes: re-check the full history once.
        if (p.getInt(KEY_SYNC_VERSION, 1) < SYNC_VERSION) {
            p.edit().remove(KEY_LAST_SYNC).remove(KEY_BACKLOG_QUERY).remove(KEY_PAGE_TOKEN)
                .putInt(KEY_SYNC_VERSION, SYNC_VERSION).apply()
        }

        // Start a new backlog, or continue the saved one.
        if (p.getString(KEY_BACKLOG_QUERY, null) == null) {
            val last = p.getLong(KEY_LAST_SYNC, 0L)
            // Overlap a day so late-delivered mail isn't missed; duplicates are filtered.
            val window = "after:${maxOf(if (last > 0) last - 86_400 else 0L, trackingStartSeconds())}"
            p.edit()
                .putString(KEY_BACKLOG_QUERY, "$QUERY $window")
                .putLong(KEY_BACKLOG_STARTED, System.currentTimeMillis() / 1000)
                .remove(KEY_PAGE_TOKEN)
                .putInt(KEY_LAST_SCANNED, 0)
                .putInt(KEY_LAST_DETECTED, 0)
                .apply()
        }
        val query = p.getString(KEY_BACKLOG_QUERY, null)!!
        var pageToken = p.getString(KEY_PAGE_TOKEN, null)
        var stored = 0

        while (System.currentTimeMillis() < deadline) {
            val page = try {
                listPage(token, query, pageToken, PAGE_SIZE)
            } catch (e: IllegalStateException) {
                // Expired page token: restart this backlog from the top (duplicates are skipped).
                if (pageToken != null && e.message?.contains("400") == true) {
                    p.edit().remove(KEY_PAGE_TOKEN).apply()
                    pageToken = null
                    continue
                }
                throw e
            }

            val (detected, newlyStored) = process(token, page.ids, database)
            stored += newlyStored
            if (newlyStored > 0) FinVaultRepository(database).autoPostPendingSms()

            pageToken = page.nextPageToken
            p.edit()
                .putString(KEY_PAGE_TOKEN, pageToken)
                .putInt(KEY_LAST_SCANNED, p.getInt(KEY_LAST_SCANNED, 0) + page.ids.size)
                .putInt(KEY_LAST_DETECTED, p.getInt(KEY_LAST_DETECTED, 0) + detected)
                .putLong(KEY_TOTAL_SCANNED, p.getLong(KEY_TOTAL_SCANNED, 0L) + page.ids.size)
                .putLong(KEY_LAST_RUN, System.currentTimeMillis())
                .putBoolean(KEY_NEEDS_RECONNECT, false)
                .remove(KEY_LAST_ERROR)
                .apply()

            if (pageToken == null) {
                // Backlog finished: next time only look at mail since it started.
                p.edit()
                    .putLong(KEY_LAST_SYNC, p.getLong(KEY_BACKLOG_STARTED, System.currentTimeMillis() / 1000))
                    .remove(KEY_BACKLOG_QUERY)
                    .remove(KEY_PAGE_TOKEN)
                    .apply()
                FinVaultRepository(database).removeEmailDuplicates()
                return RunResult(stored, false)
            }
        }
        return RunResult(stored, true)
    }

    private data class Page(val ids: List<String>, val nextPageToken: String?)

    private fun listPage(token: String, query: String, pageToken: String?, size: Int): Page {
        val url = "https://gmail.googleapis.com/gmail/v1/users/me/messages?maxResults=$size&q=" +
                URLEncoder.encode(query, "UTF-8") + (pageToken?.let { "&pageToken=$it" } ?: "")
        val json = JSONObject(get(token, url))
        val messages = json.optJSONArray("messages")
        val ids = (0 until (messages?.length() ?: 0)).map { messages!!.getJSONObject(it).getString("id") }
        return Page(ids, json.optString("nextPageToken").takeIf { it.isNotEmpty() })
    }

    private data class Mail(val sender: String, val text: String, val receivedAt: Long)

    private fun getMessage(token: String, id: String): Mail {
        val json = JSONObject(get(token, "https://gmail.googleapis.com/gmail/v1/users/me/messages/$id?format=full"))
        val payload = json.getJSONObject("payload")
        val headers = payload.optJSONArray("headers")
        var from = ""
        var subject = ""
        for (i in 0 until (headers?.length() ?: 0)) {
            val h = headers!!.getJSONObject(i)
            when (h.optString("name").lowercase()) {
                "from" -> from = h.optString("value")
                "subject" -> subject = h.optString("value")
            }
        }
        val plain = StringBuilder()
        val html = StringBuilder()
        collectText(payload, plain, html)
        val body = EmailText.preferredBody(subject, plain.toString(), EmailText.htmlToText(html.toString()), json.optString("snippet"))
        return Mail(
            sender = EmailText.sender(from),
            text = EmailText.clean(subject, body.ifBlank { json.optString("snippet") }),
            receivedAt = json.optString("internalDate").toLongOrNull() ?: System.currentTimeMillis()
        )
    }

    private fun collectText(part: JSONObject, plain: StringBuilder, html: StringBuilder) {
        val mime = part.optString("mimeType")
        val data = part.optJSONObject("body")?.optString("data").orEmpty()
        if (data.isNotEmpty()) {
            val text = String(Base64.decode(data, Base64.URL_SAFE or Base64.NO_WRAP), Charsets.UTF_8)
            if (mime == "text/plain") plain.append(text).append('\n')
            if (mime == "text/html") html.append(text).append('\n')
        }
        val parts = part.optJSONArray("parts") ?: return
        for (i in 0 until parts.length()) collectText(parts.getJSONObject(i), plain, html)
    }

    /** Retries Gmail's per-user rate limit (429 / 403 rateLimitExceeded) with exponential backoff. */
    private fun get(token: String, url: String): String {
        var delayMs = 1_000L
        repeat(6) { attempt ->
            try {
                return getOnce(token, url)
            } catch (e: RateLimited) {
                if (attempt == 5) throw IllegalStateException("Gmail rate limit — will continue automatically")
                Thread.sleep(delayMs + (0..500).random())
                delayMs *= 2
            }
        }
        error("unreachable")
    }

    private class RateLimited : Exception()

    private fun getOnce(token: String, url: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.setRequestProperty("Authorization", "Bearer $token")
        connection.connectTimeout = 20_000
        connection.readTimeout = 30_000
        try {
            if (connection.responseCode != 200) {
                val body = connection.errorStream?.bufferedReader()?.readText().orEmpty()
                if (connection.responseCode == 429 ||
                    (connection.responseCode == 403 && body.contains("rateLimit", ignoreCase = true))
                ) throw RateLimited()
                val detail = body.takeIf { it.isNotEmpty() }
                    ?.let { runCatching { JSONObject(it).getJSONObject("error").getString("message") }.getOrNull() }
                error("Gmail API error ${connection.responseCode}${detail?.let { ": $it" } ?: ""}")
            }
            return connection.inputStream.bufferedReader().readText()
        } finally {
            connection.disconnect()
        }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
