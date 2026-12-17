package desk.stoney

import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import org.json.JSONObject
import java.net.Proxy
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

private val numericAddress=Regex("""(?:http://)?([0-9]{1,3}(?:\.[0-9]{1,3}){3})(?::([0-9]{1,5}))?/?""")
internal fun lanEndpoint(raw:String):HttpUrl {
    val match=requireNotNull(numericAddress.matchEntire(raw.trim()))
    val host=match.groupValues[1]
    val octets=host.split('.').map { s->s.toInt().also { require(it in 0..255 && it.toString()==s) } }
    require(octets[0]==10 || (octets[0]==172 && octets[1] in 16..31) ||
        (octets[0]==192 && octets[1]==168))
    val port=match.groupValues[2].ifEmpty{"8766"}.toInt()
    require(port in 1..65535)
    return HttpUrl.Builder().scheme("http").host(host).port(port).addPathSegments("desk/v1").build()
}

internal fun lanPairCode(raw:String):String {
    val compact=raw.filterNot{it=='-' || it.isWhitespace()}.uppercase(Locale.ROOT)
    require(compact.matches(Regex("[A-Z2-7]{20}")))
    return compact
}

private val directWifi by lazy {
    OkHttpClient.Builder().proxy(Proxy.NO_PROXY).retryOnConnectionFailure(false)
        .followRedirects(false).followSslRedirects(false)
        .connectTimeout(3,TimeUnit.SECONDS).callTimeout(14,TimeUnit.SECONDS).build()
}
private val randomBytes by lazy { SecureRandom() }
private fun randomNonce()=ByteArray(12).apply{randomBytes.nextBytes(this)}
private val packetType="application/octet-stream".toMediaType()

private fun exchangeLanPacket(request:Request,limit:Int):ByteArray =
    directWifi.newCall(request).execute().use { response->
        check(response.isSuccessful){response.code.toString()}
        val body=checkNotNull(response.body)
        check(body.contentType()==packetType && body.contentLength() in 1L..limit.toLong())
        body.bytes()
    }

// Different keys for each direction. Never send the pairing secret, song,
// headers from the legacy transport, or a plaintext command over the LAN.
internal fun lanCipher(code:String, sending:Boolean, nonce:ByteArray, aad:ByteArray, payload:ByteArray):ByteArray {
    val kdf=Mac.getInstance("HmacSHA256")
    kdf.init(SecretKeySpec(code.toByteArray(Charsets.US_ASCII),"HmacSHA256"))
    val direction=if(sending)"request" else "response"
    val key=kdf.doFinal("StoneyDesk-LAN-v1/$direction".toByteArray(Charsets.US_ASCII))
    val cipher=Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(if(sending)Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE,
        SecretKeySpec(key,"AES"),GCMParameterSpec(128,nonce))
    cipher.updateAAD(aad)
    return cipher.doFinal(payload)
}

internal fun lanRequest(conn:Connection,command:Command,tag:String):JSONObject {
    require(command.name in setOf("state","play","pause","prev","next","seek","volume","queue","play-at","lyrics"))
    val url=lanEndpoint(conn.url)
    val code=lanPairCode(conn.pin)
    val request=JSONObject().put("name",command.name).put("tag",tag)
    command.value?.let{request.put("value",it)}
    command.expected?.let{request.put("expected",it)}
    val ticket=exchangeLanPacket(Request.Builder().url(url.newBuilder().addPathSegment("ticket").build())
        .header("Cache-Control","no-store").get().build(),16)
    check(ticket.size==16)
    val nonce=randomNonce()
    val id=ticket+nonce
    val packet=id+lanCipher(code,true,nonce,ticket,request.toString().toByteArray(Charsets.UTF_8))
    val response=exchangeLanPacket(Request.Builder().url(url).post(packet.toRequestBody(packetType)).build(),16_000_028)
    check(response.size>=28)
    val bytes=lanCipher(code,false,response.copyOfRange(0,12),id,response.copyOfRange(12,response.size))
    val result=JSONObject(String(bytes,Charsets.UTF_8))
    check(!result.has("error")){result.optInt("error",502).toString()}
    return result
}
