package dev.arrhub.api

import dev.arrhub.auth.ServerConfig
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant

/** One indexer as Prowlarr lists it, joined with its failure status and usage stats. */
data class ProwlarrIndexer(
    val id: Int,
    val name: String,
    val enabled: Boolean,
    /** "torrent" or "usenet". */
    val protocol: String,
    /** "public", "semiPrivate" or "private". */
    val privacy: String?,
    val priority: Int?,
    /** Set while Prowlarr has paused the indexer after failures. */
    val disabledTill: Instant?,
    val queries: Int,
    val grabs: Int,
    val failedQueries: Int,
    val avgResponseMs: Int?,
    val raw: JsonObject,
)

/** A search result. [raw] is posted back unchanged to grab it. */
data class ProwlarrRelease(
    val guid: String,
    val indexerId: Int,
    val indexer: String,
    val title: String,
    val size: Long,
    val ageHours: Double?,
    val seeders: Int?,
    val leechers: Int?,
    val grabs: Int?,
    val protocol: String,
    val categories: List<String>,
    val infoUrl: String?,
    val raw: JsonObject,
)

data class ProwlarrHealth(val type: String, val message: String, val source: String?)

data class ProwlarrApp(val name: String, val implementation: String, val syncLevel: String?)

data class IndexerTest(val id: Int, val ok: Boolean, val problem: String?)

/** A field on an indexer template, as Prowlarr describes it. */
data class TemplateField(
    val name: String,
    val label: String,
    /** textbox, password, number, url, checkbox, select, info, ... */
    val type: String,
    val helpText: String?,
    val advanced: Boolean,
    val hidden: Boolean,
    val value: kotlinx.serialization.json.JsonElement?,
    val options: List<Pair<String, kotlinx.serialization.json.JsonElement>>,
    val order: Int,
)

data class IndexerTemplate(
    val name: String,
    val description: String?,
    val protocol: String,
    val privacy: String?,
    val language: String?,
    val fields: List<TemplateField>,
    val raw: JsonObject,
)

/** Prowlarr answers a failed save or test with a list of {propertyName, errorMessage}. */
internal fun validationMessage(e: ArrApiException): String? = runCatching {
    val el = ArrJson.parseToJsonElement(e.body)
    val list = if (el is JsonArray) el.objects() else listOfNotNull(el as? JsonObject)
    list.mapNotNull { it.str("errorMessage") ?: it.str("message") }.distinct().joinToString("\n").ifBlank { null }
}.getOrNull()

/** Prowlarr help texts carry a little HTML (<br>, links). Show them as plain text. */
internal fun plainText(html: String): String = html
    .replace(Regex("(?i)<br\\s*/?>"), "\n")
    .replace(Regex("(?i)<a\\s[^>]*>(.*?)</a>"), "$1")
    .replace(Regex("<[^>]+>"), "")
    .replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")
    .trim()

/** Search filters that match the Newznab category ranges Prowlarr uses. */
enum class ProwlarrCategory(val label: String, val ids: List<Int>) {
    ALL("All", emptyList()),
    MOVIES("Movies", listOf(2000)),
    TV("TV", listOf(5000)),
}

/** Prowlarr speaks API v1; [ArrHttp] picks that from the config's service. */
class ProwlarrClient(val config: ServerConfig) {

    suspend fun indexers(): List<ProwlarrIndexer> {
        val list = ArrHttp.get(config, "indexer").objects()
        val status = runCatching { ArrHttp.get(config, "indexerstatus").objects() }.getOrDefault(emptyList())
            .associateBy { it.int("indexerId") }
        val stats = runCatching { ArrHttp.get(config, "indexerstats").objOrNull()?.get("indexers")?.objects() }
            .getOrNull().orEmpty().associateBy { it.int("indexerId") }
        return list.mapNotNull { o ->
            val id = o.int("id") ?: return@mapNotNull null
            val st = stats[id]
            ProwlarrIndexer(
                id = id,
                name = o.str("name") ?: "Indexer $id",
                enabled = o.bool("enable") ?: true,
                protocol = o.str("protocol") ?: "unknown",
                privacy = o.str("privacy"),
                priority = o.int("priority"),
                disabledTill = status[id]?.str("disabledTill")?.let { runCatching { Instant.parse(it) }.getOrNull() }
                    ?.takeIf { it.isAfter(Instant.now()) },
                queries = st?.int("numberOfQueries") ?: 0,
                grabs = st?.int("numberOfGrabs") ?: 0,
                failedQueries = st?.int("numberOfFailedQueries") ?: 0,
                avgResponseMs = st?.int("averageResponseTime")?.takeIf { it > 0 },
                raw = o,
            )
        }.sortedWith(compareBy({ !it.enabled }, { it.name.lowercase() }))
    }

    /** Turns an indexer on or off. Prowlarr wants the whole indexer back, so send what it gave us. */
    suspend fun setEnabled(indexer: ProwlarrIndexer, on: Boolean) {
        ArrHttp.put(config, "indexer/${indexer.id}", indexer.raw.with("enable" to JsonPrimitive(on)))
    }

    /** Tests every enabled indexer. Prowlarr answers 400 with the same list when any fail. */
    suspend fun testAll(): List<IndexerTest> {
        val body = try {
            ArrHttp.post(config, "indexer/testall", JsonObject(emptyMap()))
        } catch (e: ArrApiException) {
            if (e.code != 400) throw e
            runCatching { ArrJson.parseToJsonElement(e.body) }.getOrNull() ?: throw e
        }
        return body.objects().mapNotNull { o ->
            val id = o.int("id") ?: return@mapNotNull null
            val problem = o["validationFailures"]?.objects()?.firstNotNullOfOrNull { it.str("errorMessage") }
            IndexerTest(id, o.bool("isValid") ?: (problem == null), problem)
        }
    }

    /** Removes an indexer from Prowlarr (and, on the next sync, from Radarr and Sonarr). */
    suspend fun deleteIndexer(id: Int) {
        ArrHttp.delete(config, "indexer/$id")
    }

    /** Every indexer Prowlarr knows how to add, as blank templates. Large: a few hundred entries. */
    suspend fun indexerTemplates(): List<IndexerTemplate> = ArrHttp.get(config, "indexer/schema").objects().mapNotNull { o ->
        val name = o.str("name") ?: o.str("definitionName") ?: return@mapNotNull null
        IndexerTemplate(
            name = name,
            description = o.str("description"),
            protocol = o.str("protocol") ?: "",
            privacy = o.str("privacy"),
            language = o.str("language"),
            // Keep Prowlarr's own field order: it already matches its web page.
            fields = o["fields"]?.objects().orEmpty().mapNotNull { templateField(it, o) },
            raw = o,
        )
    }.sortedBy { it.name.lowercase() }

    /** Tests then adds an indexer from a template with the user's field values. */
    suspend fun addIndexer(template: IndexerTemplate, name: String, values: Map<String, kotlinx.serialization.json.JsonElement>) {
        val profileId = runCatching { ArrHttp.get(config, "appprofile").objects().firstNotNullOfOrNull { it.int("id") } }.getOrNull() ?: 1
        val fields = template.raw["fields"]?.objects().orEmpty().map { f ->
            val key = f.str("name")
            if (key != null && key in values) f.with("value" to values.getValue(key)) else f
        }
        val body = template.raw.with(
            "name" to JsonPrimitive(name.ifBlank { template.name }),
            "enable" to JsonPrimitive(true),
            "appProfileId" to JsonPrimitive(profileId),
            "priority" to JsonPrimitive(template.raw.int("priority") ?: 25),
            "fields" to JsonArray(fields),
        )
        try {
            ArrHttp.post(config, "indexer/test", body)
            ArrHttp.post(config, "indexer", body)
        } catch (e: ArrApiException) {
            throw ArrApiException(e.code, validationMessage(e) ?: e.message.orEmpty(), e.body)
        }
    }

    private fun templateField(o: JsonObject, template: JsonObject): TemplateField? {
        val name = o.str("name") ?: return null
        var options = o["selectOptions"]?.objects().orEmpty().mapNotNull { opt ->
            val v = opt["value"] ?: return@mapNotNull null
            (opt.str("name") ?: v.toString()) to v
        }
        // Base Url's choices aren't in the field: Prowlarr fills them from the definition's indexerUrls.
        if (options.isEmpty() && o.str("type") == "select" && name.equals("baseUrl", true)) {
            options = (template["indexerUrls"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.let { p -> p.content to p } }.orEmpty()
        }
        return TemplateField(
            name = name,
            label = o.str("label") ?: name,
            type = o.str("type") ?: "textbox",
            helpText = o.str("helpText")?.let(::plainText)?.ifBlank { null },
            advanced = o.bool("advanced") ?: false,
            hidden = o.str("hidden") == "hidden",
            // A select with nothing chosen yet starts on its first choice (e.g. the main Base Url).
            value = o["value"]?.takeIf { it !is kotlinx.serialization.json.JsonNull } ?: options.firstOrNull()?.second,
            options = options,
            order = o.int("order") ?: 0,
        )
    }

    suspend fun search(query: String, category: ProwlarrCategory): List<ProwlarrRelease> {
        val url = ArrHttp.url(config, "search").newBuilder()
            .addQueryParameter("query", query)
            .addQueryParameter("type", "search")
            .addQueryParameter("limit", "100")
            .apply { category.ids.forEach { addQueryParameter("categories", it.toString()) } }
            .build()
        return ArrHttp.getUrl(config, url).objects().mapNotNull { o ->
            val guid = o.str("guid") ?: return@mapNotNull null
            ProwlarrRelease(
                guid = guid,
                indexerId = o.int("indexerId") ?: return@mapNotNull null,
                indexer = o.str("indexer") ?: "",
                title = o.str("title") ?: o.str("fileName") ?: "Untitled",
                size = o.long("size") ?: 0,
                ageHours = o.double("ageHours"),
                seeders = o.int("seeders"),
                leechers = o.int("leechers"),
                grabs = o.int("grabs"),
                protocol = o.str("protocol") ?: "",
                categories = (o["categories"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.str("name") }.orEmpty(),
                infoUrl = o.str("infoUrl"),
                raw = o,
            )
        }
    }

    /** Sends the release to the download client set up in Prowlarr. */
    suspend fun grab(release: ProwlarrRelease) {
        ArrHttp.post(config, "search", release.raw)
    }

    suspend fun health(): List<ProwlarrHealth> = ArrHttp.get(config, "health").objects().mapNotNull { o ->
        val msg = o.str("message") ?: return@mapNotNull null
        ProwlarrHealth(o.str("type") ?: "warning", msg, o.str("source"))
    }

    /** Radarr, Sonarr and others that Prowlarr pushes its indexers to. */
    suspend fun apps(): List<ProwlarrApp> = ArrHttp.get(config, "applications").objects().map { o ->
        ProwlarrApp(o.str("name") ?: "App", o.str("implementationName") ?: o.str("implementation") ?: "", o.str("syncLevel"))
    }

    /** Pushes the indexer list to every connected app now. */
    suspend fun syncApps() {
        runCommand(config, "ApplicationIndexerSync")
    }
}
