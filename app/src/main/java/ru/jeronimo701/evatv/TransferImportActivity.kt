package ru.jeronimo701.evatv

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast

/** Explicit single-file Open with / Share; the non-exported UI confirms and validates content. */
class TransferImportActivity:Activity(){
    companion object{const val ACTION_IMPORT="ru.jeronimo701.evatv.action.IMPORT_TRANSFER"}
    @Suppress("DEPRECATION")
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        val incoming=intent
        try{
            val candidate=when(incoming.action){
                Intent.ACTION_VIEW->incoming.data
                Intent.ACTION_SEND->(incoming.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                    ?:incoming.clipData?.takeIf{it.itemCount==1}?.getItemAt(0)?.uri)
                else->null
            }
            require(candidate?.scheme=="content"&&incoming.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION!=0)
            val clip=incoming.clipData
            require(clip==null||clip.itemCount==1&&clip.getItemAt(0).uri==candidate)
            val target=Intent(this,MainActivity::class.java).apply{
                action=ACTION_IMPORT;data=candidate
                clipData=ClipData.newRawUri("Televa backup",candidate)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(target)
        }catch(_:Exception){Toast.makeText(this,"Выберите один файл через файловый менеджер с разрешением на чтение",Toast.LENGTH_LONG).show()}
        finally{finish()}
    }
}
