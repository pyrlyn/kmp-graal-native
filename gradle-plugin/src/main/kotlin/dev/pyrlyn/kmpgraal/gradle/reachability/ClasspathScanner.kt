package dev.pyrlyn.kmpgraal.gradle.reachability

import dev.pyrlyn.kmpgraal.gradle.reachability.Rule.Kind
import dev.pyrlyn.kmpgraal.gradle.reachability.Rule.Origin
import dev.pyrlyn.kmpgraal.gradle.reachability.Rule.Owner
import java.io.File
import java.io.IOException
import java.io.UncheckedIOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.util.HexFormat
import java.util.TreeMap
import java.util.TreeSet
import java.util.jar.JarFile

/**
 * Reads classpath entries without modifying them and reports what each one contributes: bytes,
 * classes, multi-release overrides for the target JDK, embedded Native Image metadata and
 * service descriptors. Jars and exploded class directories go through the same code path.
 */
internal class ClasspathScanner private constructor(private val javaRelease: Int?) {
    /**
     * @param label       path-free display name (never an absolute path: reports are shared and cached)
     * @param coordinates resolved module or project identity, null when Gradle did not resolve it
     * @param owner       forces the owner of contained metadata (configured directories), else derived
     * @param classpath   false for metadata-only directories that are not on the image classpath
     */
    data class Source(val file: File, val label: String, val coordinates: String?, val owner: Owner?, val classpath: Boolean)

    data class Result(
        val entries: List<Map<String, Any?>>,
        val rules: List<Rule>,
        val duplicateClasses: List<Map<String, Any?>>,
        val duplicateResources: List<Map<String, Any?>>,
    )

    private fun interface Content {
        @Throws(IOException::class)
        fun read(): ByteArray
    }

    private class Item(val path: String, val size: Long, val content: Content)

    private val entries = ArrayList<Map<String, Any?>>()
    private val rules = ArrayList<Rule>()
    private val classOwners = TreeMap<String, MutableList<String>>()
    private val resourceOwners = TreeMap<String, MutableList<String>>()

    private fun entry(source: Source, index: Int) {
        val file = source.file
        val json = LinkedHashMap<String, Any?>()
        if (index >= 0) json["index"] = index
        json["name"] = source.label
        if (source.classpath) json["coordinates"] = source.coordinates ?: "UNKNOWN"
        if (file.isDirectory) {
            json["kind"] = if (source.classpath) "directory" else "metadata-directory"
            contents(source, json, directoryItems(file.toPath()), false, null)
        } else if (file.isFile && file.name.endsWith(".jar")) {
            json["kind"] = "jar"
            json["sha256"] = sha256(Files.readAllBytes(file.toPath()))
            json["bytes"] = file.length()
            JarFile(file).use { jar ->
                val manifest = jar.manifest
                val multiRelease = manifest != null &&
                    "true".equals(manifest.mainAttributes.getValue("Multi-Release"), ignoreCase = true)
                val items = ArrayList<Item>()
                for (jarEntry in jar.stream().filter { !it.isDirectory }.toList()) {
                    items.add(Item(jarEntry.name, jarEntry.size, Content { jar.getInputStream(jarEntry).use { it.readAllBytes() } }))
                }
                items.sortBy { it.path }
                contents(source, json, items, true, multiRelease)
            }
        } else {
            // Native Image ignores such entries too; listing them keeps classpath order auditable.
            json["kind"] = if (file.exists()) "file" else "missing"
        }
        entries.add(json)
    }

    private fun contents(source: Source, json: MutableMap<String, Any?>, items: List<Item>, jar: Boolean, multiRelease: Boolean?) {
        var classes = 0
        var resources = 0
        var providers = 0
        var resourceBytes = 0L
        var signed = false
        val versions = TreeSet<Int>()
        val overridden = TreeSet<String>()
        val metadata = ArrayList<Map<String, Any?>>()
        val digest = if (jar) null else newDigest()
        val fallbackOwner = defaultOwner(source)
        for (item in items) {
            val path = item.path
            if (digest != null) {
                // Directory identity is its sorted (path, content hash) list: stable across checkouts.
                digest.update("$path\u0000${sha256(item.content.read())}\n".toByteArray(StandardCharsets.UTF_8))
            }
            if (path.startsWith(VERSIONS_ROOT)) {
                val slash = path.indexOf('/', VERSIONS_ROOT.length)
                val version = if (slash < 0) null else parseVersion(path.substring(VERSIONS_ROOT.length, slash))
                if (version != null) {
                    versions.add(version)
                    if (javaRelease != null && version <= javaRelease) overridden.add(path.substring(slash + 1))
                }
                continue
            }
            if (path.startsWith(SERVICES_ROOT) && path.indexOf('/', SERVICES_ROOT.length) < 0) {
                providers += services(source, path, item)
                continue
            }
            if (!source.classpath || path.startsWith(METADATA_ROOT)) {
                val name = path.substring(path.lastIndexOf('/') + 1)
                if (MetadataParser.isMetadataFile(name)) {
                    metadata.add(metadata(source, items, item, fallbackOwner))
                } else if (path.startsWith(METADATA_ROOT) && PROVENANCE != name) {
                    metadata.add(opaque(source, item, fallbackOwner))
                }
                continue
            }
            if (path.startsWith("META-INF/")) {
                signed = signed || path.matches(Regex("META-INF/[^/]+\\.(SF|RSA|DSA|EC)"))
                continue
            }
            if (path.endsWith(".class")) {
                if (path == "module-info.class") continue
                classes++
                classOwners.getOrPut(path.substring(0, path.length - 6).replace('/', '.')) { ArrayList() }.add(source.label)
            } else {
                resources++
                resourceBytes += maxOf(item.size, 0L)
                resourceOwners.getOrPut(path) { ArrayList() }.add(source.label)
            }
        }
        if (digest != null) json["sha256"] = HexFormat.of().formatHex(digest.digest())
        if (source.classpath) {
            json["classes"] = classes
            val resourceTotals = LinkedHashMap<String, Any?>()
            resourceTotals["count"] = resources
            resourceTotals["bytes"] = resourceBytes
            json["resources"] = resourceTotals
            if (jar) json["signed"] = signed
            if (providers > 0) json["serviceProviders"] = providers
        }
        if (multiRelease == true) {
            val mr = LinkedHashMap<String, Any?>()
            mr["versions"] = ArrayList(versions)
            mr["target"] = javaRelease ?: "UNKNOWN"
            mr["overriddenEntries"] = if (javaRelease == null) "UNKNOWN" else overridden.size
            json["multiRelease"] = mr
        } else if (versions.isNotEmpty()) {
            // Versioned entries without the manifest attribute are inert at run time.
            json["inertVersionedEntries"] = ArrayList(versions)
        }
        if (metadata.isNotEmpty()) json["metadata"] = metadata
    }

    private fun metadata(source: Source, items: List<Item>, item: Item, fallbackOwner: Owner): Map<String, Any?> {
        val bytes = item.content.read()
        val hash = sha256(bytes)
        val directory = item.path.substring(0, item.path.lastIndexOf('/') + 1)
        var owner = fallbackOwner
        var generator: String? = null
        for (sibling in items) {
            if (sibling.path != directory + PROVENANCE) continue
            // The sidecar lets a metadata producer say what the JSON schema cannot: that the rules
            // are a trace of one workload, or generator output. An unreadable sidecar changes nothing.
            try {
                val provenance = Json.asObject(Json.parse(String(sibling.content.read(), StandardCharsets.UTF_8)))
                if (provenance != null) {
                    val declared = Owner.parse(provenance["owner"].toString())
                    if (declared != null) owner = declared
                    val name = provenance["generator"]
                    if (name is String) generator = name
                }
            } catch (malformed: RuntimeException) {
                rules.add(
                    Rule.of(
                        Kind.UNKNOWN, directory + PROVENANCE, null, null, null, "unparseable provenance sidecar",
                        Origin(fallbackOwner, source.label, directory + PROVENANCE, null),
                    ),
                )
            }
        }
        val origin = Origin(owner, source.label, item.path, hash)
        val parsed = MetadataParser.parse(
            item.path.substring(item.path.lastIndexOf('/') + 1),
            String(bytes, StandardCharsets.UTF_8), origin,
        )
        rules.addAll(parsed)
        val json = LinkedHashMap<String, Any?>()
        json["path"] = item.path
        json["sha256"] = hash
        json["owner"] = owner.id
        if (generator != null) json["generator"] = generator
        json["rules"] = parsed.size
        return json
    }

    /** Files such as native-image.properties carry build arguments, not rules: listed, not parsed. */
    private fun opaque(source: Source, item: Item, owner: Owner): Map<String, Any?> {
        val hash = sha256(item.content.read())
        rules.add(
            Rule.of(
                Kind.UNKNOWN, item.path, null, null, null, "Native Image configuration file that is not rule metadata",
                Origin(owner, source.label, item.path, hash),
            ),
        )
        val json = LinkedHashMap<String, Any?>()
        json["path"] = item.path
        json["sha256"] = hash
        json["owner"] = owner.id
        json["rules"] = "UNKNOWN"
        return json
    }

    private fun services(source: Source, path: String, item: Item): Int {
        val service = path.substring(SERVICES_ROOT.length)
        val bytes = item.content.read()
        val origin = Origin(defaultOwner(source), source.label, path, sha256(bytes))
        var count = 0
        for (line in String(bytes, StandardCharsets.UTF_8).split(Regex("\\R"))) {
            val comment = line.indexOf('#')
            val provider = (if (comment < 0) line else line.substring(0, comment)).strip()
            if (provider.isEmpty()) continue
            rules.add(Rule.of(Kind.SERVICE_PROVIDER, service, provider, null, null, null, origin))
            count++
        }
        return count
    }

    companion object {
        private const val METADATA_ROOT = "META-INF/native-image/"
        private const val SERVICES_ROOT = "META-INF/services/"
        private const val VERSIONS_ROOT = "META-INF/versions/"
        const val PROVENANCE = "reachability-provenance.json"

        /** @param javaRelease feature version of the target JDK for multi-release resolution, null if unknown */
        fun scan(sources: List<Source>, javaRelease: Int?): Result {
            val scanner = ClasspathScanner(javaRelease)
            var index = 0
            for (source in sources) {
                try {
                    scanner.entry(source, if (source.classpath) index++ else -1)
                } catch (ex: IOException) {
                    throw UncheckedIOException("Cannot read " + source.label, ex)
                }
            }
            return Result(
                scanner.entries, scanner.rules,
                duplicates(scanner.classOwners, "class"), duplicates(scanner.resourceOwners, "resource"),
            )
        }

        /**
         * Resolved external modules are third-party libraries; project outputs and files Gradle did
         * not resolve from a repository were put on the classpath by the build itself.
         */
        private fun defaultOwner(source: Source): Owner {
            if (source.owner != null) return source.owner
            return if (source.coordinates != null && !source.coordinates.startsWith("project ")) Owner.LIBRARY else Owner.APPLICATION
        }

        private fun directoryItems(root: Path): List<Item> {
            val items = ArrayList<Item>()
            Files.walk(root).use { paths ->
                for (path in paths.filter { Files.isRegularFile(it) }.toList()) {
                    val relative = root.relativize(path).toString().replace(File.separatorChar, '/')
                    items.add(Item(relative, Files.size(path), Content { Files.readAllBytes(path) }))
                }
            }
            items.sortBy { it.path }
            return items
        }

        /** First classpath entry wins at run time, so the report names it explicitly. */
        private fun duplicates(owners: Map<String, List<String>>, what: String): List<Map<String, Any?>> {
            val result = ArrayList<Map<String, Any?>>()
            for (entry in owners.entries) {
                if (entry.value.size < 2) continue
                val json = LinkedHashMap<String, Any?>()
                json[what] = entry.key
                json["winner"] = entry.value[0]
                json["entries"] = entry.value
                result.add(json)
            }
            return result
        }

        private fun parseVersion(text: String): Int? =
            try {
                Integer.valueOf(text)
            } catch (notVersioned: NumberFormatException) {
                null
            }

        fun sha256(bytes: ByteArray): String = HexFormat.of().formatHex(newDigest().digest(bytes))

        private fun newDigest(): MessageDigest =
            try {
                MessageDigest.getInstance("SHA-256")
            } catch (impossible: NoSuchAlgorithmException) {
                throw IllegalStateException(impossible)
            }
    }
}
