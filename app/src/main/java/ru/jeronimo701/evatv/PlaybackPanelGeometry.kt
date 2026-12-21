package ru.jeronimo701.evatv

import kotlin.math.max

/** Pure bottom-panel geometry; Android supplies density-scaled hit sizes. */
internal object PlaybackPanelGeometry {
    data class Button<T>(val key:T,val width:Int)
    data class Rect(val x:Int,val y:Int,val width:Int,val height:Int)
    data class Placed<T>(val key:T,val x:Int,val y:Int,val width:Int,val height:Int)
    data class Plan<T>(val buttons:List<Placed<T>>,val plates:List<Rect>)
    private data class Group<T>(val children:List<Placed<T>>,val width:Int,val height:Int)

    data class StandardBands(val primary:Rect,val overflow:Rect?,val padding:Int) {
        val primaryTop:Int get()=primary.y+padding
        val overflowTop:Int get()=(overflow?.y?:primary.height)+padding
        val plates:List<Rect> get()=listOfNotNull(primary,overflow)
    }

    /** HUD and timeline sit outside the primary plate; extra icon rows have their own tray. */
    fun standardBands(width:Int,primaryHeight:Int,overflowHeight:Int,padding:Int,gap:Int):StandardBands {
        val main=Rect(0,0,width,primaryHeight+2*padding)
        val tray=if(overflowHeight>0)Rect(0,main.height+gap,width,overflowHeight+2*padding) else null
        return StandardBands(main,tray,padding)
    }

    const val MIN_SCALE_PERCENT=85
    const val MAX_SCALE_PERCENT=200
    const val DEFAULT_DOCK_GAP_DP=4
    const val MAX_DOCK_GAP_DP=10

    fun clampScale(percent:Int)=percent.coerceIn(MIN_SCALE_PERCENT,MAX_SCALE_PERCENT)
    fun clampDockGap(gap:Int)=gap.coerceIn(0,MAX_DOCK_GAP_DP)
    fun isFirstInstall(firstInstallTime:Long,lastUpdateTime:Long)=firstInstallTime>0L&&firstInstallTime==lastUpdateTime

    /** Prefer the configured size; only fit down when wrapped controls would clip vertically. */
    fun fitScale(requested:Int,availableHeight:Int,contentHeight:(Int)->Int):Int {
        val wanted=clampScale(requested)
        if(availableHeight<=0||contentHeight(wanted)<=availableHeight)return wanted
        if(wanted==MIN_SCALE_PERCENT||contentHeight(MIN_SCALE_PERCENT)>availableHeight)return MIN_SCALE_PERCENT
        var best=MIN_SCALE_PERCENT
        var low=MIN_SCALE_PERCENT/5+1
        var high=(wanted-1)/5
        while(low<=high){
            val middle=(low+high)/2
            val percent=middle*5
            if(contentHeight(percent)<=availableHeight){best=percent;low=middle+1}
            else high=middle-1
        }
        return best
    }

    /** The painted Dock face stays square even if a future container stretches its hit area. */
    fun squareFace(width:Int,height:Int,inset:Int):Rect {
        val side=minOf(width,height).coerceAtLeast(0)
        val padding=inset.coerceIn(0,side/2)
        return Rect((width-side)/2+padding,(height-side)/2+padding,side-2*padding,side-2*padding)
    }

    data class DockPlacement(val stacked:Boolean,val shift:Int,val titleWidth:Int,val actionWidth:Int)

    fun dockPlacement(width:Int,wantedActions:Int,hasTitle:Boolean,wantedShift:Int,
        minTitle:Int,gap:Int,minWrappedActions:Int):DockPlacement {
        val safe=width.coerceAtLeast(0)
        val actions=wantedActions.coerceIn(0,safe)
        if(!hasTitle)return DockPlacement(false,wantedShift.coerceIn(0,safe-actions),0,actions)
        val inlineRoom=safe-actions-gap-minTitle
        if(inlineRoom>=0){
            val shift=wantedShift.coerceIn(0,inlineRoom/2)
            return DockPlacement(false,shift,safe-actions-gap-2*shift,actions)
        }
        // On separate rows, move the anchors equally and let action rows wrap inside the new lane.
        val minLane=maxOf(minTitle,minOf(actions,minWrappedActions)).coerceAtMost(safe)
        val shift=wantedShift.coerceIn(0,safe-minLane)
        return DockPlacement(true,shift,safe-shift,minOf(actions,safe-shift))
    }

    fun showTimeline(archive:Boolean,seekable:Boolean,durationMs:Long)=archive&&seekable&&durationMs>0

    fun legendLeft(center:Int,labelWidth:Int,left:Int,right:Int)=
        (center-labelWidth/2).coerceIn(left,(right-labelWidth).coerceAtLeast(left))

    internal fun inwardOffsets(room:Int,left:Int,right:Int):Pair<Int,Int> {
        val safe=room.coerceAtLeast(0)
        val requestedLeft=left.coerceIn(0,safe)
        val requestedRight=right.coerceIn(0,safe)
        val sum=requestedLeft.toLong()+requestedRight
        if(sum<=safe)return requestedLeft to requestedRight
        val first=(requestedLeft.toLong()*safe/sum).toInt()
        return first to (safe-first)
    }

    fun <T> layout(width:Int,cell:Int,primary:Int,gap:Int,inset:Int,
        groups:List<List<Button<T>>>,split:Boolean,moveLeft:Int=0,moveRight:Int=0,buttonGap:Int=0):Plan<T>{
        if(width<=0)return Plan(emptyList(),emptyList())
        val lists=groups.filter { it.isNotEmpty() }
        if(lists.isEmpty())return Plan(emptyList(),emptyList())

        fun group(list:List<Button<T>>,limit:Int,firstAlignRight:Boolean):Group<T>{
            val pad=inset.coerceAtMost((limit-1).coerceAtLeast(0)/2)
            val maxInner=(limit-2*pad).coerceAtLeast(1)
            val spacing=buttonGap.coerceIn(0,maxInner/4)
            val rows=mutableListOf<MutableList<Pair<Button<T>,Int>>>()
            var sofar=0
            for(button in list){
                val w=button.width.coerceIn(1,maxInner)
                if(rows.isEmpty()||sofar+spacing+w>maxInner){rows.add(mutableListOf());sofar=0}
                if(rows.last().isNotEmpty())sofar+=spacing
                rows.last().add(button to w);sofar+=w
            }
            fun rowWidth(row:List<Pair<Button<T>,Int>>)=row.sumOf{it.second}+(row.size-1)*spacing
            val inner=rows.maxOf(::rowWidth)
            val result=ArrayList<Placed<T>>()
            var y=pad
            rows.forEachIndexed{rowIndex,row->
                val height=if(split||row.any{it.first.width==primary})primary else cell
                var x=pad+if(firstAlignRight)inner-rowWidth(row) else 0
                row.forEach{(button,w)->
                    val h=w // Square buttons, centered within the row's height.
                    result+=Placed(button.key,x,y+(height-h)/2,w,h);x+=w+spacing
                }
                y+=height+if(rowIndex<rows.lastIndex)spacing/2 else 0
            }
            return Group(result,inner+2*pad,y+pad)
        }

        val arranged=ArrayList<Triple<Group<T>,Int,Int>>()
        if(split&&lists.size==2){
            val leftTarget=lists[0].sumOf{it.width}+2*inset
            val enough=width>=leftTarget+gap+minOf(2,lists[1].size)*cell+2*inset
            if(enough){
                val left=group(lists[0],leftTarget,false)
                val right=group(lists[1],width-left.width-gap,true)
                val h=max(left.height,right.height)
                val (dxLeft,dxRight)=inwardOffsets(width-left.width-right.width-gap,moveLeft,moveRight)
                arranged+=Triple(left,dxLeft,h-left.height)
                arranged+=Triple(right,width-right.width-dxRight,0)
            }else{
                val left=group(lists[0],width,false)
                val right=group(lists[1],width,true)
                arranged+=Triple(left,moveLeft.coerceIn(0,width-left.width),0)
                arranged+=Triple(right,width-right.width-moveRight.coerceIn(0,width-right.width),left.height+inset)
            }
        }else{
            val dock=group(lists.flatten(),width,!split)
            arranged+=Triple(dock,if(split)0 else width-dock.width,0)
        }
        val buttons=arranged.flatMap{(g,x,y)->g.children.map{it.copy(x=it.x+x,y=it.y+y)}}
        val plates=arranged.map{(g,x,y)->Rect(x,y,g.width,g.height)}
        return Plan(buttons,plates)
    }
}

