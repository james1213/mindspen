package app.mindspen.android.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Nazwy plików załączników — te same zasady co w wersji webowej (attachments.test.ts). */
class AttachmentNamesTest {
    @Test
    fun reencodedPhotoGetsJpgExtension() {
        assertEquals("IMG_0001.jpg", AttachmentImporter.fileNameFor("IMG_0001.HEIC", "image/jpeg", true))
        assertEquals("foto.jpeg", AttachmentImporter.fileNameFor("foto.jpeg", "image/jpeg", true))
        assertEquals("zdjecie", AttachmentImporter.fileNameFor(null, "image/png", true))
        assertEquals("raport.pdf", AttachmentImporter.fileNameFor("raport.pdf", "application/pdf", false))
    }

    @Test
    fun longNameIsShortenedKeepingExtension() {
        val n = AttachmentImporter.fileNameFor("a".repeat(300) + ".pdf", "application/pdf", false)
        assertEquals(255, n.length)
        assertTrue(n.endsWith(".pdf"))
    }

    @Test
    fun blobStoreAddressesFilesBySha256() {
        val store = BlobStore(kotlin.io.path.createTempDirectory("blobs").toFile())
        val (sha, size) = store.write("abc".toByteArray())
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", sha)
        assertEquals(3L, size)
        assertTrue(store.has(sha))
    }
}
