package ru.jeronimo701.evatv
import java.io.*
import org.junit.Assert.*
import org.junit.Test

class TransferEnvelopeTest {
    private val password="кот-🔑-слово".toCharArray()
    private val data=ByteArray(140_000){(it*37).toByte()}
    private fun pack(kind:TransferEnvelope.Kind,pass:CharArray?,body:ByteArray=data):ByteArray{
        val out=ByteArrayOutputStream()
        TransferEnvelope.writer(out,kind,pass).use{it.write(body)}
        return out.toByteArray()
    }
    private fun unpack(bytes:ByteArray,kind:TransferEnvelope.Kind,pass:CharArray?):ByteArray=
        TransferEnvelope.reader(ByteArrayInputStream(bytes),kind,pass).use{it.readBytes()}
    @Test fun encryptedChunksRoundTripAndRandomSalt(){
        val a=pack(TransferEnvelope.Kind.SETTINGS,password)
        val b=pack(TransferEnvelope.Kind.SETTINGS,password)
        assertFalse(a.contentEquals(b))
        assertArrayEquals(data,unpack(a,TransferEnvelope.Kind.SETTINGS,password))
        assertTrue(TransferEnvelope.header(ByteArrayInputStream(a)).protected)
        assertFalse(a.toString(Charsets.ISO_8859_1).contains(data.copyOfRange(0,32).toString(Charsets.ISO_8859_1)))
    }
    @Test fun wrongPasswordCorruptionTruncationTrailingAndReorderFail(){
        val a=pack(TransferEnvelope.Kind.SETTINGS,password)
        assertThrows(Exception::class.java){unpack(a,TransferEnvelope.Kind.SETTINGS,"bad".toCharArray())}
        val changed=a.clone();changed[changed.size/2]=(changed[changed.size/2].toInt() xor 1).toByte()
        assertThrows(Exception::class.java){unpack(changed,TransferEnvelope.Kind.SETTINGS,password)}
        assertThrows(Exception::class.java){unpack(a.copyOf(a.size-1),TransferEnvelope.Kind.SETTINGS,password)}
        assertThrows(Exception::class.java){unpack(a+0.toByte(),TransferEnvelope.Kind.SETTINGS,password)}
        val header="TELEVA-XFER-1".length+26
        val chunk=64*1024+5+16
        val reordered=a.copyOfRange(0,header)+a.copyOfRange(header+chunk,header+2*chunk)+a.copyOfRange(header,header+chunk)+a.copyOfRange(header+2*chunk,a.size)
        assertThrows(Exception::class.java){unpack(reordered,TransferEnvelope.Kind.SETTINGS,password)}
    }
    @Test fun plainSanitizedGuideChecksumAndTypeSeparation(){
        val a=pack(TransferEnvelope.Kind.GUIDE,null)
        assertFalse(TransferEnvelope.header(ByteArrayInputStream(a)).protected)
        assertArrayEquals(data,unpack(a,TransferEnvelope.Kind.GUIDE,null))
        assertThrows(Exception::class.java){unpack(a,TransferEnvelope.Kind.SETTINGS,null)}
        val changed=a.clone();changed[100]=(changed[100].toInt() xor 1).toByte()
        assertThrows(Exception::class.java){unpack(changed,TransferEnvelope.Kind.GUIDE,null)}
        assertThrows(Exception::class.java){pack(TransferEnvelope.Kind.SETTINGS,null)}
        assertThrows(Exception::class.java){pack(TransferEnvelope.Kind.SETTINGS,charArrayOf())}
    }
    @Test fun independentlyDerivedPbkdf2KeyDecryptsFirstGcmFrame(){
        val raw=pack(TransferEnvelope.Kind.SETTINGS,"standard-password".toCharArray(),byteArrayOf(11,22,33))
        val headerSize="TELEVA-XFER-1".length+26
        val header=raw.copyOfRange(0,headerSize)
        val salt=header.copyOfRange(headerSize-24,headerSize-8)
        val nonce=header.copyOfRange(headerSize-8,headerSize)+byteArrayOf(0,0,0,0)
        val key=javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(javax.crypto.spec.PBEKeySpec("standard-password".toCharArray(),salt,210_000,256)).encoded
        val cipher=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.DECRYPT_MODE,javax.crypto.spec.SecretKeySpec(key,"AES"),javax.crypto.spec.GCMParameterSpec(128,nonce))
        cipher.updateAAD(header+java.nio.ByteBuffer.allocate(9).putInt(0).put(0).putInt(3).array())
        assertArrayEquals(byteArrayOf(11,22,33),cipher.doFinal(raw.copyOfRange(headerSize+5,headerSize+5+3+16)))
        key.fill(0)
    }
    @Test fun oneCharacterPasswordPermittedAndOptionalEncryptedGuide(){
        val a=pack(TransferEnvelope.Kind.GUIDE,charArrayOf('1'),byteArrayOf(1,2,3))
        assertArrayEquals(byteArrayOf(1,2,3),unpack(a,TransferEnvelope.Kind.GUIDE,charArrayOf('1')))
    }
}
