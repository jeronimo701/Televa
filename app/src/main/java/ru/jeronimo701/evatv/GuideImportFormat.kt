package ru.jeronimo701.evatv

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.util.zip.GZIPInputStream

/** Classify only the bounded content prefix. Full verification stays in the transactional importer. */
internal object GuideImportFormat {
    enum class Kind(val xml:Boolean,val needsPassword:Boolean){
        SNAPSHOT(false,false),ENCRYPTED_SNAPSHOT(false,true),XMLTV(true,false),XMLTV_GZIP(true,false)
    }
    private const val PREFIX_LIMIT=16*1024
    private const val COMPRESSED_PROBE_LIMIT=128*1024
    private val root=Regex("""^<(?:(?:[A-Za-z_][A-Za-z0-9_.-]*):)?tv(?=[\s/>])""")
    private val ordinaryDoctype=Regex("""^<!DOCTYPE\s+tv(?:\s+(?:SYSTEM\s+(?:"[^"\r\n<>\[\]]*"|'[^'\r\n<>\[\]]*')|PUBLIC\s+(?:"[^"\r\n<>\[\]]*"|'[^'\r\n<>\[\]]*')\s+(?:"[^"\r\n<>\[\]]*"|'[^'\r\n<>\[\]]*')))?\s*>""")
    private fun prefix(input:InputStream,count:Int):ByteArray{
        val out=ByteArrayOutputStream(count)
        val b=ByteArray(minOf(count,4096))
        while(out.size()<count){
            val n=input.read(b,0,minOf(b.size,count-out.size()))
            if(n<=0)break
            out.write(b,0,n)
        }
        return out.toByteArray()
    }
    private fun xmltvPrefix(bytes:ByteArray):Boolean {
        if(bytes.isEmpty())return false
        // Root and XML prologue are ASCII even for legacy declared encodings.
        // UTF-16/32 roots need their byte order recognized without decoding the file.
        fun byte(i:Int)=bytes.getOrNull(i)?.toInt()?.and(255)?:-1
        val charset=when{
            byte(0)==0&&byte(1)==0&&byte(2)==0xfe&&byte(3)==0xff -> charset("UTF-32BE")
            byte(0)==0xff&&byte(1)==0xfe&&byte(2)==0&&byte(3)==0 -> charset("UTF-32LE")
            byte(0)==0xfe&&byte(1)==0xff -> Charsets.UTF_16BE
            byte(0)==0xff&&byte(1)==0xfe -> Charsets.UTF_16LE
            byte(0)==0&&byte(1)==0&&byte(2)==0&&byte(3)==0x3c -> charset("UTF-32BE")
            byte(0)==0x3c&&byte(1)==0&&byte(2)==0&&byte(3)==0 -> charset("UTF-32LE")
            byte(0)==0&&byte(1)==0x3c -> Charsets.UTF_16BE
            byte(0)==0x3c&&byte(1)==0 -> Charsets.UTF_16LE
            else -> Charsets.ISO_8859_1
        }
        val offset=if(byte(0)==0xef&&byte(1)==0xbb&&byte(2)==0xbf)3 else 0
        var text=String(bytes,offset,bytes.size-offset,charset).removePrefix("\uFEFF").trimStart()
        // Bounded prologue scan: do not accept arbitrary XML, HTML, entity DTD,
        // or an embedded <tv> inside another document.
        repeat(64){
            when{
                text.startsWith("<!--") -> {
                    val end=text.indexOf("-->",4);if(end<0)return false
                    text=text.substring(end+3).trimStart()
                }
                text.startsWith("<?") -> {
                    val end=text.indexOf("?>",2);if(end<0)return false
                    text=text.substring(end+2).trimStart()
                }
                text.startsWith("<!DOCTYPE") -> {
                    val match=ordinaryDoctype.find(text)?:return false
                    text=text.substring(match.range.last+1).trimStart()
                }
                else -> return root.find(text)!=null
            }
        }
        return false
    }

    /** Never closes or consumes [input]; successful classification lets caller pass the same stream to import. */
    fun detect(input:BufferedInputStream):Kind {
        input.mark(COMPRESSED_PROBE_LIMIT+1)
        try{
            val head=prefix(input,16)
            input.reset()
            if(TransferEnvelope.hasMagic(head)){
                val header=TransferEnvelope.header(input)
                require(header.kind==TransferEnvelope.Kind.GUIDE){"Expected a guide file"}
                return if(header.protected)Kind.ENCRYPTED_SNAPSHOT else Kind.SNAPSHOT
            }
            if(head.size>=2&&(head[0].toInt() and 255)==0x1f&&(head[1].toInt() and 255)==0x8b){
                // Bound compressed header reads and inflated prefix separately;
                // gzip bomb and entire XML parser limits remain enforced later.
                val bounded=object:FilterInputStream(input){
                    var remaining=COMPRESSED_PROBE_LIMIT
                    override fun read():Int{
                        if(remaining<=0)return -1
                        return super.read().also{if(it>=0)remaining--}
                    }
                    override fun read(b:ByteArray,off:Int,len:Int):Int{
                        if(remaining<=0)return -1
                        return super.read(b,off,minOf(len,remaining)).also{if(it>0)remaining-=it}
                    }
                    override fun close()=Unit
                }
                GZIPInputStream(bounded).use{require(xmltvPrefix(prefix(it,PREFIX_LIMIT))){"Expected XMLTV document"}}
                return Kind.XMLTV_GZIP
            }
            require(xmltvPrefix(prefix(input,PREFIX_LIMIT))){"Unsupported guide file"}
            return Kind.XMLTV
        }finally{input.reset()}
    }
}
