package ru.jeronimo701.evatv

import java.io.*
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Versioned, bounded streaming transfer. Each chunk and final marker is bound to its sequence and header. */
internal object TransferEnvelope {
    enum class Kind(val marker:Int,val limit:Long){SETTINGS(1,200L*1024*1024),GUIDE(2,384L*1024*1024)}
    private val magic="TELEVA-XFER-1".toByteArray(Charsets.US_ASCII)
    private const val CHUNK=64*1024
    private const val ROUNDS=210_000
    data class Header(val kind:Kind,val protected:Boolean)
    private data class Info(val kind:Kind,val protected:Boolean,val raw:ByteArray,val salt:ByteArray,val nonce:ByteArray)
    private fun readInfo(input:DataInputStream):Info {
        val raw=ByteArray(magic.size+2+16+8)
        input.readFully(raw)
        require(raw.copyOfRange(0,magic.size).contentEquals(magic)){"Unsupported file"}
        val kind=Kind.entries.singleOrNull{it.marker==raw[magic.size].toInt()}?:error("Unsupported kind")
        val flag=raw[magic.size+1].toInt()
        require(flag in 0..1 && (kind!=Kind.SETTINGS||flag==1)){"Invalid transfer header"}
        return Info(kind,flag==1,raw,raw.copyOfRange(magic.size+2,magic.size+18),raw.copyOfRange(magic.size+18,raw.size))
    }
    fun hasMagic(prefix:ByteArray):Boolean=prefix.size>=magic.size&&prefix.copyOfRange(0,magic.size).contentEquals(magic)
    fun header(input:InputStream):Header = readInfo(DataInputStream(input)).let{Header(it.kind,it.protected)}
    private fun makeInfo(kind:Kind,protected:Boolean):Info {
        val rng=SecureRandom()
        val salt=ByteArray(16).also(rng::nextBytes);val nonce=ByteArray(8).also(rng::nextBytes)
        return Info(kind,protected,magic+byteArrayOf(kind.marker.toByte(),if(protected)1 else 0)+salt+nonce,salt,nonce)
    }

    /** Explicit UTF-8 PBKDF2-HMAC-SHA256 avoids platform/provider Unicode differences on API 24. */
    private fun key(password:CharArray,salt:ByteArray):ByteArray {
        require(password.isNotEmpty()&&password.size<=1024){"Password required"}
        val encoded=Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT).encode(CharBuffer.wrap(password))
        val bytes=ByteArray(encoded.remaining());encoded.get(bytes)
        val mac=Mac.getInstance("HmacSHA256")
        val first=salt+byteArrayOf(0,0,0,1)
        try {
            mac.init(SecretKeySpec(bytes,"HmacSHA256"))
            var u=mac.doFinal(first);val result=u.clone()
            repeat(ROUNDS-1){val previous=u;u=mac.doFinal(previous);previous.fill(0);for(i in result.indices)result[i]=(result[i].toInt() xor u[i].toInt()).toByte()}
            u.fill(0);return result
        }finally{bytes.fill(0);if(encoded.hasArray())encoded.array().fill(0)}
    }
    private fun aad(info:Info,index:Int,final:Boolean,length:Int)=info.raw+ByteBuffer.allocate(9).putInt(index).put(if(final)1 else 0).putInt(length).array()
    private fun crypt(info:Info,key:ByteArray?,index:Int,final:Boolean,length:Int,bytes:ByteArray,encrypt:Boolean):ByteArray{
        val associated=aad(info,index,final,length)
        if(!info.protected){
            val digest=MessageDigest.getInstance("SHA-256")
            digest.update(associated)
            if(encrypt){digest.update(bytes);return bytes+digest.digest()}
            require(bytes.size==length+32)
            val result=bytes.copyOf(length)
            digest.update(result)
            require(MessageDigest.isEqual(digest.digest(),bytes.copyOfRange(length,bytes.size))){"Damaged file"}
            return result
        }
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        val nonce=info.nonce+ByteBuffer.allocate(4).putInt(index).array()
        cipher.init(if(encrypt)Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE,SecretKeySpec(requireNotNull(key),"AES"),GCMParameterSpec(128,nonce))
        cipher.updateAAD(associated)
        return cipher.doFinal(bytes)
    }

    fun writer(output:OutputStream,kind:Kind,password:CharArray?):OutputStream {
        require(kind!=Kind.SETTINGS||password!=null)
        val info=makeInfo(kind,password!=null)
        val secret=password?.let{key(it,info.salt)}
        val out=DataOutputStream(output)
        out.write(info.raw)
        return object:OutputStream(){
            private val buffer=ByteArray(CHUNK)
            private var used=0;private var index=0;private var total=0L
            private var closed=false
            private fun frame(final:Boolean){
                val n=used;require(!final||n==0)
                val body=buffer.copyOf(n)
                try{out.writeInt(n);out.writeBoolean(final);out.write(crypt(info,secret,index++,final,n,body,true))}
                finally{body.fill(0);buffer.fill(0);used=0}
            }
            override fun write(b:Int){write(byteArrayOf(b.toByte()),0,1)}
            override fun write(b:ByteArray,off:Int,len:Int){
                check(!closed);require(off>=0&&len>=0&&off<=b.size-len)
                require(total+len<=kind.limit){"Transfer too large"};total+=len
                var p=off;var remaining=len
                while(remaining>0){val n=minOf(CHUNK-used,remaining);b.copyInto(buffer,used,p,p+n);p+=n;used+=n;remaining-=n;if(used==CHUNK)frame(false)}
            }
            override fun close(){
                if(closed)return
                closed=true
                try{if(used>0)frame(false);frame(true);out.flush()}
                finally{secret?.fill(0);buffer.fill(0);out.close()}
            }
        }
    }

    /** EOF is returned only after authentication/checksum of the terminal marker and exact physical EOF. */
    fun reader(input:InputStream,kind:Kind,password:CharArray?):InputStream {
        val data=DataInputStream(input)
        val info=readInfo(data)
        require(info.kind==kind&&info.protected==(password!=null)){"Wrong type or password"}
        val secret=password?.let{key(it,info.salt)}
        return object:InputStream(){
            private var buffer=ByteArray(0);private var pos=0;private var index=0;private var total=0L
            private var final=false;private var closed=false
            private fun next():Boolean {
                if(final)return false
                val length=data.readInt();val flag=data.readUnsignedByte();require(flag in 0..1);val end=flag==1
                require(length in 0..CHUNK && (end==(length==0))){"Invalid chunk"}
                require(total+length<=kind.limit){"Transfer too large"}
                val encrypted=ByteArray(length+if(info.protected)16 else 32)
                data.readFully(encrypted)
                buffer.fill(0)
                buffer=crypt(info,secret,index++,end,length,encrypted,false);pos=0
                require(buffer.size==length)
                total+=length
                if(end){require(data.read()==-1){"Trailing transfer data"};final=true;return false}
                return true
            }
            override fun read():Int {if(pos==buffer.size&&!next())return -1;return buffer[pos++].toInt() and 255}
            override fun read(b:ByteArray,off:Int,len:Int):Int {
                check(!closed);require(off>=0&&len>=0&&off<=b.size-len);if(len==0)return 0
                if(pos==buffer.size&&!next())return -1
                val n=minOf(len,buffer.size-pos);buffer.copyInto(b,off,pos,pos+n);pos+=n;return n
            }
            override fun close(){if(!closed){closed=true;secret?.fill(0);buffer.fill(0);data.close()}}
        }
    }
    fun putString(out:DataOutputStream,value:String,max:Int=1_000_000){
        val bytes=value.toByteArray(Charsets.UTF_8);require(bytes.size<=max){"Field too large"};out.writeInt(bytes.size);out.write(bytes)
    }
    fun getString(input:DataInputStream,max:Int=1_000_000):String{
        val size=input.readInt();require(size in 0..max){"Invalid field length"}
        val b=ByteArray(size);input.readFully(b)
        return Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(b)).toString()
    }
    fun putNullable(out:DataOutputStream,value:String?,max:Int){out.writeBoolean(value!=null);if(value!=null)putString(out,value,max)}
    fun getNullable(input:DataInputStream,max:Int)=if(input.readBoolean())getString(input,max)else null
}
