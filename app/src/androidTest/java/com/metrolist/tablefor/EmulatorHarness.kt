package com.metrolist.tablefor

import android.content.Context
import android.util.Base64
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.memoryCacheSettings
import com.google.firebase.firestore.firestoreSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Simulated users on the Firebase emulators, each with their own FirebaseApp on the demo project, so the real
 * matching code runs as several phones would. Never the app's default FirebaseApp, which is the real project.
 *
 * Run with the emulators started for the run, and their ports passed as instrumentation arguments:
 * `-Pandroid.testInstrumentationRunnerArguments.firestorePort=…` and `…authPort=…`. Without them the tests skip.
 */
class EmulatorHarness {
    val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val args = InstrumentationRegistry.getArguments()
    val host: String = args.getString("emulatorHost") ?: "10.0.2.2"
    val firestorePort: Int = args.getString("firestorePort")?.toIntOrNull() ?: 0
    val authPort: Int = args.getString("authPort")?.toIntOrNull() ?: 0

    private val apps = mutableListOf<SimUser>()

    init {
        quietAnalytics()
        assumeTrue(
            "The emulator tests need the Firebase emulators: pass firestorePort and authPort",
            firestorePort > 0 && authPort > 0
        )
    }

    /** A signed-up user on the emulators, with the app's own matcher and Firestore backend. */
    inner class SimUser(val app: FirebaseApp, val db: FirebaseFirestore, val auth: FirebaseAuth, val name: String) {
        val uid: String get() = checkNotNull(auth.currentUser?.uid)
        val member: GroupMember get() = GroupMember(uid, name, "Member", 5f, "None")
        val refusals = AtomicInteger()

        /** A new matcher for this account, as after the app restarts. The groups it has left are kept on this phone. */
        fun newMatcher(): Matcher = Matcher(
            backend = FirestoreMatchingBackend(db, auth),
            leftGroups = SharedPrefsLeftGroups { context },
            log = { message, error ->
                if (message.contains("refused")) refusals.incrementAndGet()
                Log.d(TAG, "$name: $message${error?.let { " ($it)" } ?: ""}")
            }
        )

        val matcher: Matcher = newMatcher()

        /** The app's group listeners, on this user's Firestore. */
        fun repository() = FirebaseRepository(context, db, auth)
    }

    /** Signs up a new user on the Auth emulator, and checks that everything they use is the demo project on the emulators. */
    suspend fun newUser(name: String): SimUser {
        val appName = "sim-${UUID.randomUUID()}"
        val options = FirebaseOptions.Builder()
            .setProjectId(PROJECT_ID)
            .setApplicationId("1:000000000000:android:0000000000000000")
            .setApiKey("demo-api-key")
            .build()
        val app = FirebaseApp.initializeApp(context, options, appName)
        val db = FirebaseFirestore.getInstance(app)
        db.useEmulator(host, firestorePort)
        db.firestoreSettings = firestoreSettings { setLocalCacheSettings(memoryCacheSettings {}) }
        val auth = FirebaseAuth.getInstance(app)
        auth.useEmulator(host, authPort)
        auth.createUserWithEmailAndPassword("${appName.takeLast(12)}@example.com", "password123").await()

        val user = SimUser(app, db, auth, name)
        apps += user
        requireDemoOnEmulator(user)
        // A first read from the server, on its own. It starts this user's Firestore client now rather than when
        // everyone starts together: in one run, five clients starting at the same moment in this process crashed
        // inside the Firestore SDK. A phone has only one.
        db.collection("dinner_groups").document("not-a-group").get(Source.SERVER).await()
        return user
    }

    /** Fails unless this user's app, Firestore and Auth are the demo project on the emulators. */
    suspend fun requireDemoOnEmulator(user: SimUser) {
        assertTrue("Not the default app", user.app.name != FirebaseApp.DEFAULT_APP_NAME)
        assertEquals(PROJECT_ID, user.app.options.projectId)
        assertTrue("A demo project", user.app.options.projectId!!.startsWith("demo-"))
        val settings = user.db.firestoreSettings
        assertEquals("$host:$firestorePort", settings.host)
        assertTrue("Firestore on the emulator, without TLS", !settings.isSslEnabled)
        assertTrue("Firestore of this app", user.db.app == user.app)
        // The Auth emulator's ID tokens aren't signed, and name the project they're for.
        val token = checkNotNull(user.auth.currentUser?.getIdToken(false)?.await()?.token)
        val header = String(Base64.decode(token.substringBefore('.'), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING))
        val payload = JSONObject(
            String(Base64.decode(token.split('.')[1], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING))
        )
        assertTrue("An unsigned emulator token: $header", JSONObject(header).optString("alg") == "none")
        assertEquals(PROJECT_ID, payload.optString("aud"))
    }

    /** Clears every document and account on the emulators, and lets go of every simulated user. */
    suspend fun reset() {
        for (user in apps) {
            try {
                user.db.terminate().await()
                user.app.delete()
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't shut down ${user.name}", e)
            }
        }
        apps.clear()
        http("DELETE", "http://$host:$firestorePort/emulator/v1/projects/$PROJECT_ID/databases/(default)/documents")
        http("DELETE", "http://$host:$authPort/emulator/v1/projects/$PROJECT_ID/accounts")
    }

    // --- Runs everyone together ---

    /** Runs [action] for each user at the same moment, and waits for all of them. Each result or failure is kept. */
    suspend fun <T> together(users: List<SimUser>, action: suspend (SimUser) -> T): List<Result<T>> = coroutineScope {
        val start = CompletableDeferred<Unit>()
        val ready = AtomicInteger()
        val runs = users.map { user ->
            async(Dispatchers.IO) {
                ready.incrementAndGet()
                start.await()
                runCatching { action(user) }
            }
        }
        while (ready.get() < users.size) delay(5)
        delay(50)
        start.complete(Unit)
        runs.awaitAll()
    }

    // --- Documents with the rules off ---

    /** Creates a document as the emulator's owner, which the rules don't apply to. */
    suspend fun createWithRulesOff(collection: String, id: String, fields: Map<String, Any?>) {
        val body = JSONObject().put("fields", restFields(fields)).toString()
        http("POST", "$documentsUrl/$collection?documentId=$id", body)
    }

    /** Every dinner group, read as the emulator's owner, with its raw fields. */
    suspend fun allGroups(): Map<String, Map<String, Any?>> {
        val text = http("GET", "$documentsUrl/dinner_groups?pageSize=1000")
        val documents = JSONObject(text).optJSONArray("documents") ?: JSONArray()
        return (0 until documents.length()).associate { i ->
            val document = documents.getJSONObject(i)
            val id = document.getString("name").substringAfterLast('/')
            id to fromRestFields(document.optJSONObject("fields") ?: JSONObject())
        }
    }

    /**
     * Checks every group but [except]: no member twice; the member entries match the member IDs; at most 6;
     * FULL exactly at 6; CANCELLED exactly when empty; and nobody in two OPEN or FULL groups.
     */
    suspend fun checkEveryGroup(except: Set<String> = emptySet()): Map<String, Map<String, Any?>> {
        val groups = allGroups()
        val inOpenGroups = mutableMapOf<String, String>()
        for ((id, fields) in groups) {
            if (id in except) continue
            val memberIds = (fields["memberIds"] as List<*>).map { it as String }
            val entryIds = (fields["members"] as List<*>).map { (it as Map<*, *>)["id"] as String }
            val status = fields["status"] as String
            assertEquals("$id: no member twice", memberIds.distinct(), memberIds)
            assertEquals("$id: the member entries match the IDs", memberIds.sorted(), entryIds.sorted())
            assertTrue("$id: at most 6", memberIds.size <= MAX_GROUP_SIZE)
            assertEquals("$id: FULL exactly at 6", memberIds.size == MAX_GROUP_SIZE, status == STATUS_FULL)
            assertEquals("$id: CANCELLED exactly when empty", memberIds.isEmpty(), status == STATUS_CANCELLED)
            if (status == STATUS_OPEN || status == STATUS_FULL) {
                for (uid in memberIds) {
                    val other = inOpenGroups.put(uid, id)
                    assertTrue("$uid is in both $other and $id", other == null)
                }
            }
        }
        return groups
    }

    private val documentsUrl = "http://$host:$firestorePort/v1/projects/$PROJECT_ID/databases/(default)/documents"

    private suspend fun http(method: String, url: String, body: String? = null): String = withContext(Dispatchers.IO) {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.setRequestProperty("Authorization", "Bearer owner")
            connection.connectTimeout = 10_000
            connection.readTimeout = 30_000
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = connection.responseCode
            val text = (if (code < 400) connection.inputStream else connection.errorStream)?.bufferedReader()?.readText().orEmpty()
            check(code < 400) { "$method $url: $code $text" }
            text
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        const val PROJECT_ID = "demo-tablefor"
        const val TAG = "MatchingEmulatorTest"

        /** A Firestore REST timestamp, for a creation time [millisAgo] before now. */
        fun timestampAgo(millisAgo: Long): RestTimestamp = RestTimestamp(System.currentTimeMillis() - millisAgo)
    }
}

/**
 * The tests run in the debug app's process, whose default FirebaseApp is the real project. Nothing here uses it,
 * but Analytics collects on its own, so it's switched off for the test run.
 */
fun quietAnalytics() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    com.google.firebase.analytics.FirebaseAnalytics.getInstance(context).setAnalyticsCollectionEnabled(false)
}

/** A timestamp field, for [EmulatorHarness.createWithRulesOff]. */
data class RestTimestamp(val millis: Long)

private fun restFields(fields: Map<String, Any?>): JSONObject =
    JSONObject().apply { fields.forEach { (key, value) -> put(key, restValue(value)) } }

private fun restValue(value: Any?): JSONObject = when (value) {
    null -> JSONObject().put("nullValue", JSONObject.NULL)
    is String -> JSONObject().put("stringValue", value)
    is Boolean -> JSONObject().put("booleanValue", value)
    is Int, is Long -> JSONObject().put("integerValue", value.toString())
    is Float, is Double -> JSONObject().put("doubleValue", (value as Number).toDouble())
    is RestTimestamp -> JSONObject().put(
        "timestampValue",
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(Date(value.millis))
    )
    is List<*> -> JSONObject().put("arrayValue", JSONObject().put("values", JSONArray(value.map(::restValue))))
    is Map<*, *> -> JSONObject().put(
        "mapValue",
        JSONObject().put("fields", restFields(value.entries.associate { it.key as String to it.value }))
    )
    else -> error("Can't write $value")
}

private fun fromRestFields(fields: JSONObject): Map<String, Any?> =
    fields.keys().asSequence().associateWith { fromRestValue(fields.getJSONObject(it)) }

private fun fromRestValue(value: JSONObject): Any? = when {
    value.has("stringValue") -> value.getString("stringValue")
    value.has("booleanValue") -> value.getBoolean("booleanValue")
    value.has("integerValue") -> value.getString("integerValue").toLong()
    value.has("doubleValue") -> value.getDouble("doubleValue")
    value.has("timestampValue") -> value.getString("timestampValue")
    value.has("arrayValue") -> value.getJSONObject("arrayValue").optJSONArray("values")
        ?.let { values -> (0 until values.length()).map { fromRestValue(values.getJSONObject(it)) } }
        .orEmpty()
    value.has("mapValue") -> fromRestFields(value.getJSONObject("mapValue").optJSONObject("fields") ?: JSONObject())
    else -> null
}
