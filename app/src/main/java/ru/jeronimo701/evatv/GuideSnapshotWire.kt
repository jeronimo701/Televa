package ru.jeronimo701.evatv

import java.io.DataInputStream
import java.io.DataOutputStream

/** Portable EPG records. The default format never contains provider URLs, logos or catchup IDs. */
internal object GuideSnapshotWire {
    const val MAX_ROWS=650_000
    private const val VERSION=1
    fun header(out:DataOutputStream,created:Long,rows:Int){
        require(created>0&&rows in 1..MAX_ROWS)
        out.writeInt(VERSION);out.writeLong(created);out.writeInt(rows)
    }
    data class Info(val created:Long,val rows:Int)
    fun readHeader(input:DataInputStream):Info{
        require(input.readInt()==VERSION){"Unsupported guide version"}
        val at=input.readLong();val rows=input.readInt()
        require(at>0&&rows in 1..MAX_ROWS)
        return Info(at,rows)
    }
    private fun valid(p:TvProgramme){
        require(p.channelId.isNotBlank()&&p.channelId.length<=512&&p.title.isNotBlank()&&p.title.length<=1024&&
            p.startMs>0&&p.stopMs>p.startMs&&p.stopMs-p.startMs<=7*86_400_000L&&p.channelNames.size<=24)
    }
    fun write(out:DataOutputStream,p:TvProgramme){
        valid(p)
        TransferEnvelope.putString(out,p.channelId,2048)
        out.writeLong(p.startMs);out.writeLong(p.stopMs)
        TransferEnvelope.putString(out,p.title,4096)
        out.writeInt(p.channelNames.size)
        p.channelNames.forEach{TransferEnvelope.putString(out,it,2048)}
        TransferEnvelope.putNullable(out,p.description?.take(900),3600)
    }
    fun read(input:DataInputStream):TvProgramme{
        val id=TransferEnvelope.getString(input,2048)
        val start=input.readLong();val stop=input.readLong()
        val title=TransferEnvelope.getString(input,4096)
        val n=input.readInt();require(n in 0..24)
        val names=List(n){TransferEnvelope.getString(input,2048)}
        val description=TransferEnvelope.getNullable(input,3600)
        return TvProgramme(id,start,stop,title,names,description=description).also(::valid)
    }
}
