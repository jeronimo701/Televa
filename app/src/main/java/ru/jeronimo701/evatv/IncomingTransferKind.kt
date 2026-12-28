package ru.jeronimo701.evatv

import java.io.BufferedInputStream

/** Determine transfer route using content, never extension/MIME supplied by another app. */
internal object IncomingTransferKind {
    fun detect(input:BufferedInputStream):Int{
        input.mark(64)
        val head=ByteArray(16)
        var size=0
        while(size<head.size){val n=input.read(head,size,head.size-size);if(n<=0)break;size+=n}
        input.reset()
        if(TransferEnvelope.hasMagic(head.copyOf(size))){
            val header=TransferEnvelope.header(input)
            if(header.kind==TransferEnvelope.Kind.SETTINGS){
                require(header.protected)
                return 403
            }
            require(header.kind==TransferEnvelope.Kind.GUIDE)
            return 405
        }
        GuideImportFormat.detect(input)
        return 405
    }
}
