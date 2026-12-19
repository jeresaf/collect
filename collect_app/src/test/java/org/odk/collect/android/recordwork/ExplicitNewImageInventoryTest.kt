package org.odk.collect.android.recordwork

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class ExplicitNewImageInventoryTest {
    private fun id(n: Long) = UUID(0,n)
    private fun instance(n: Long) = "uuid:" + id(n)
    private fun png() = byteArrayOf(0x89.toByte(),0x50,0x4e,0x47,0x0d,0x0a,0x1a,0x0a,1,2,3,4)
    private fun binding() = ExplicitNewImageInventory.Binding(id(1),id(2),id(3),id(4),id(5),id(6),id(7),
        instance(8),instance(9),"a".repeat(64),"b".repeat(64),"c".repeat(64),"d".repeat(64))
    private fun rejected(block: () -> Unit) = assertTrue(runCatching(block).exceptionOrNull() is IllegalArgumentException)

    @Test fun exactCrossPlatformVectorAndInventoryMutation() {
        val b = binding()
        val payload = png()
        val evidence = ExplicitNewImageInventory.compute(b,"/data/photo","image/png",payload)
        assertEquals("4353a1de7e0dcc4e87350e22d5c9ee9f3e70e8ce9c31533ec991bee8870c4814",evidence.sha256)
        assertEquals("protected-efc58c219e3537e38ca535c42cd3e2272ccba38e6f04a60835be8d02f9193a06.png",evidence.filename)
        assertEquals("f5958ab8ce69c438bb8950fd301e17319a46f87d0f414609c00521453e8aea89",evidence.inventorySha256)
        assertEquals(12,evidence.bytes)
        assertArrayEquals(png(),payload)
        assertEquals(evidence,ExplicitNewImageInventory.compute(b,"/data/photo","image/png",png()))
        for (changed in listOf(b.copy(receipt=id(10)),b.copy(attempt=id(11)),b.copy(revisionSha256="e".repeat(64)))) {
            val altered = ExplicitNewImageInventory.compute(changed,"/data/photo","image/png",png())
            assertNotEquals(evidence.inventorySha256,altered.inventorySha256)
        }
        assertNotEquals(evidence,ExplicitNewImageInventory.compute(b,"/data/other","image/png",png()))
        payload[11] = 5
        assertNotEquals(evidence,ExplicitNewImageInventory.compute(b,"/data/photo","image/png",payload))
    }

    @Test fun rejectsUnsupportedProfilesAndConflictingIdentities() {
        val b = binding()
        for (path in listOf("/data/meta/instanceID","/data/deprecatedID","/data/photo[1]",
            "/data/group/repeat/photo","/data/../photo","photo","/data/Meta/photo","/data/deviceID"))
            rejected { ExplicitNewImageInventory.compute(b,path,"image/png",png()) }
        for (mime in listOf("image/webp","image/jpeg","image/png; charset=utf-8","IMAGE/PNG"))
            rejected { ExplicitNewImageInventory.compute(b,"/data/photo",mime,png()) }
        for (bytes in listOf(ByteArray(0),ByteArray(1_500_001),ByteArray(12)))
            rejected { ExplicitNewImageInventory.compute(b,"/data/photo","image/png",bytes) }
        rejected { b.copy(receipt=id(0)) }
        rejected { b.copy(revisionSha256="D".repeat(64)) }
        rejected { b.copy(reservedInstance=b.sourceInstance) }
        val jpeg = byteArrayOf(0xff.toByte(),0xd8.toByte(),0xff.toByte(),0,1,2,3,4,5,6,7,8)
        assertTrue(ExplicitNewImageInventory.compute(b,"/data/group/photo","image/jpeg",jpeg).filename.endsWith(".jpg"))
    }
}
