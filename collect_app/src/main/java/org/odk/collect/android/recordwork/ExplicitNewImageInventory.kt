package org.odk.collect.android.recordwork

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/**
 * Inert commitment for a candidate newly selected direct image, NOT a media
 * authorization or proof of capture origin, image decoding or native field
 * validity. A future gate must independently verify those facts and live
 * consent, binding, revision and frozen bytes. No store, transport or ordinary
 * editor can consume authority from this object.
 */
internal object ExplicitNewImageInventory {
    private const val MAX_IMAGE = 1_500_000
    private val pathPattern = Regex("/[A-Za-z_][A-Za-z0-9_.-]*(/[A-Za-z_][A-Za-z0-9_.-]*){1,2}")
    private val hashPattern = Regex("[0-9a-f]{64}")
    private val zero = UUID(0, 0)

    data class Binding(
        val project: UUID, val actor: UUID, val work: UUID, val source: UUID, val target: UUID,
        val receipt: UUID, val attempt: UUID, val sourceInstance: String, val reservedInstance: String,
        val targetXFormSha256: String, val envelopeSha256: String, val signatureSha256: String,
        val revisionSha256: String
    ) {
        init {
            require(listOf(project, actor, work, source, target, receipt, attempt).none { it == zero })
            require(validInstance(sourceInstance) && validInstance(reservedInstance) &&
                sourceInstance != reservedInstance)
            require(listOf(targetXFormSha256, envelopeSha256, signatureSha256, revisionSha256)
                .all(hashPattern::matches))
        }
    }

    data class Evidence(val fieldPath: String, val filename: String, val mime: String, val bytes: Int,
                        val sha256: String, val inventorySha256: String)

    fun compute(binding: Binding, path: String, mime: String, image: ByteArray): Evidence {
        require(path.length <= 128 && pathPattern.matches(path) && path.removePrefix("/").split("/")
            .none { it.lowercase(Locale.ROOT) in setOf("meta", "instanceid", "deprecatedid", "deviceid") })
        require(image.size in 12..MAX_IMAGE)
        val snapshot = image.copyOf()
        try {
            val extension = when {
                mime == "image/png" && startsWith(snapshot, 0x89,0x50,0x4e,0x47,0x0d,0x0a,0x1a,0x0a) -> "png"
                mime == "image/jpeg" && startsWith(snapshot, 0xff,0xd8,0xff) -> "jpg"
                else -> throw IllegalArgumentException("Unsupported new image candidate")
            }
            val sha = hex(hash().digest(snapshot))
            val name = "protected-" + hex(hash().digest((binding.reservedInstance +
                "\ndirect\n" + path + "\n" + sha).toByteArray(Charsets.UTF_8))) + "." + extension
            val inventory = hash()
            for (field in listOf("DC_EXPLICIT_NEW_IMAGE_INVENTORY_V1",
                binding.project.toString(), binding.actor.toString(), binding.work.toString(),
                binding.source.toString(), binding.target.toString(), binding.receipt.toString(),
                binding.attempt.toString(), binding.sourceInstance, binding.reservedInstance,
                binding.targetXFormSha256, binding.envelopeSha256, binding.signatureSha256,
                binding.revisionSha256, path, name, mime, snapshot.size.toString(), sha)) {
                val bytes = field.toByteArray(Charsets.UTF_8)
                inventory.update(ByteBuffer.allocate(4).putInt(bytes.size).array())
                inventory.update(bytes)
            }
            return Evidence(path, name, mime, snapshot.size, sha, hex(inventory.digest()))
        } finally { snapshot.fill(0) }
    }

    private fun validInstance(instance: String): Boolean {
        if (!instance.startsWith("uuid:")) return false
        return try {
            val parsed = UUID.fromString(instance.substring(5))
            parsed != zero && instance == "uuid:$parsed"
        } catch (_: IllegalArgumentException) { false }
    }

    private fun startsWith(bytes: ByteArray, vararg prefix: Int): Boolean =
        bytes.size >= prefix.size && prefix.indices.all { (bytes[it].toInt() and 255) == prefix[it] }

    private fun hash(): MessageDigest = MessageDigest.getInstance("SHA-256")
    private fun hex(digest: ByteArray): String = digest.joinToString("") { "%02x".format(it.toInt() and 255) }
}
