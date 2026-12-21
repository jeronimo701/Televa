package ru.jeronimo701.evatv

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/** Non-exported; Android's installer receives a read grant for one fixed file. */
class TelevaUpdateProvider:ContentProvider(){
    override fun onCreate()=true

    private fun checked(uri:Uri):File {
        val ctx=context?:throw FileNotFoundException()
        if(uri!=Companion.uri(ctx))throw FileNotFoundException("Unknown update URI")
        return apk(ctx).takeIf{it.isFile}?:throw FileNotFoundException("Update is not available")
    }
    override fun getType(uri:Uri)=if(context?.let{uri==Companion.uri(it)}==true)APK_MIME else null
    override fun openFile(uri:Uri,mode:String):ParcelFileDescriptor{
        if(mode!="r")throw FileNotFoundException("Read only")
        return ParcelFileDescriptor.open(checked(uri),ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun query(uri:Uri,projection:Array<out String>?,selection:String?,selectionArgs:Array<out String>?,sortOrder:String?):Cursor{
        val file=checked(uri)
        val cols=projection?:arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE)
        return MatrixCursor(cols).apply{addRow(cols.map{when(it){
            OpenableColumns.DISPLAY_NAME->file.name
            OpenableColumns.SIZE->file.length()
            else->null
        }})}
    }
    override fun insert(uri:Uri,values:ContentValues?):Uri?=throw UnsupportedOperationException()
    override fun update(uri:Uri,values:ContentValues?,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException()
    override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException()

    companion object {
        const val APK_MIME="application/vnd.android.package-archive"
        private const val NAME="Televa-update.apk"
        fun apk(context:Context)=File(File(context.cacheDir,"github-update"),NAME)
        fun uri(context:Context)=Uri.Builder().scheme("content")
            .authority(context.packageName+".update").appendPath(NAME).build()
    }
}
