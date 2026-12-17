package desk.stoney

import org.junit.Assert.*
import org.junit.Test

class LanTransportTest {
    private val code="ABCDE23456FGHIJ56723"

    @Test fun onlyUnambiguousPrivateIpv4IsAccepted() {
        assertEquals("http://192.168.1.80:8766/desk/v1",lanEndpoint("192.168.1.80").toString())
        assertEquals(7333,lanEndpoint("http://172.16.255.254:7333/").port)
        assertEquals("10.1.2.3",lanEndpoint("10.1.2.3").host)
        for(raw in listOf("192.168.5.1:0","192.168.5.1:65536","172.15.5.1","172.32.5.1",
            "1.1.1.1","127.0.0.1","100.70.0.1","10.0.0.05","10.1.2.256","10.1.2.3/x",
            "10.1.2.3@host","foo.local","192.168.1.8?x")) {
            assertTrue(raw,runCatching { lanEndpoint(raw) }.isFailure)
        }
        assertEquals(code,lanPairCode("abcde-23456 fghij-56723"))
        assertTrue(runCatching { lanPairCode("ABCDE-01234-ABCDE-23456") }.isFailure)
    }

    private fun String.bytesFromHex()=chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test fun desktopWireVectorsAndAuthentication() {
        val ticket=ByteArray(16){it.toByte()}
        val nonce=ByteArray(12){it.toByte()}
        val request="""{"name":"state"}""".toByteArray()
        val expected="43618fd5ee3873fd1f78d5ce4ee27bae6844ea83a6934a97b36f0053896b6a14".bytesFromHex()
        assertArrayEquals(expected,lanCipher(code,true,nonce,ticket,request))
        val reply="2c9eeaec3b3c867071f5ec6d85f447ff199d144d0f3b2a98ed07b82438c724d7".bytesFromHex()
        assertArrayEquals("""{"playing":true}""".toByteArray(),lanCipher(code,false,nonce,ticket+nonce,reply))
        assertTrue(runCatching { lanCipher(code,false,nonce,nonce+ticket,reply) }.isFailure)
    }
}
