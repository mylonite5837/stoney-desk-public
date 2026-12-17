package desk.stoney

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.snap
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

private val capsule=RoundedCornerShape(50)
internal val glassPanel=Color(0xc412182a)
internal val fieldShape=RoundedCornerShape(18.dp)

@Composable
internal fun glassFieldColors()=OutlinedTextFieldDefaults.colors(
    focusedBorderColor=Color.White.copy(.55f),unfocusedBorderColor=Color.Transparent,
    focusedLabelColor=Color.White,unfocusedLabelColor=Color.White.copy(.78f),cursorColor=Color.White)

@Composable
internal fun GlassAction(onClick:()->Unit,enabled:Boolean=true,primary:Boolean=false,
    content:@Composable RowScope.()->Unit){
    TextButton(onClick=onClick,enabled=enabled,shape=capsule,
        modifier=Modifier.padding(horizontal=3.dp,vertical=2.dp).alpha(if(enabled)1f else .48f)
            .glass(capsule,pressable=enabled,selection=!primary),
        colors=ButtonDefaults.textButtonColors(contentColor=Color.White,
            containerColor=if(primary)Color(0x554980ce) else Color.Transparent),
        contentPadding=PaddingValues(horizontal=15.dp,vertical=8.dp),content=content)
}

@Composable
internal fun GlassSwitch(checked:Boolean,onCheckedChange:(Boolean)->Unit){
    val direction=if(LocalLayoutDirection.current==LayoutDirection.Rtl)-1f else 1f
    val setChecked by rememberUpdatedState(onCheckedChange)
    var drag by remember(checked){mutableStateOf<Float?>(null)}
    val position=animateFloatAsState(drag?:(if(checked)1f else 0f),
        if(drag!=null)snap() else spring(.83f,490f),label="开关位置")
    val tint by animateColorAsState(if(checked)Color(0xbb23bb70) else Color(0x40303549),label="开关状态")
    Box(Modifier.size(66.dp,48.dp).toggleable(checked,role=Role.Switch,onValueChange=onCheckedChange)
        .pointerInput(checked,direction){
            val travel=24.dp.toPx()
            var point=0f
            detectHorizontalDragGestures(
                onDragStart={point=if(checked)1f else 0f},
                onDragCancel={drag=null},
                onDragEnd={
                    drag=null
                    if((point>=.5f)!=checked)setChecked(point>=.5f)
                }
            ){change,_->
                point=(.5f+direction*(change.position.x-size.width*.5f)/travel).coerceIn(0f,1f)
                drag=point
            }
        }
        .dragLens(LensControl.TOGGLE,active=drag!=null,key=checked){position.value}, contentAlignment=Alignment.Center) {
        Box(Modifier.size(56.dp,32.dp).glass(capsule,pressable=false).background(tint,capsule))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GlassSlider(value:Float,onValueChange:(Float)->Unit,modifier:Modifier=Modifier,
    enabled:Boolean=true,valueRange:ClosedFloatingPointRange<Float> = 0f..1f,steps:Int=0,
    onValueChangeFinished:(()->Unit)?=null){
    val interaction=remember{MutableInteractionSource()}
    val dragging by interaction.collectIsDraggedAsState()
    val fraction=((value-valueRange.start)/(valueRange.endInclusive-valueRange.start)).coerceIn(0f,1f)
    Slider(value=value,onValueChange=onValueChange,
        modifier=modifier.alpha(if(enabled)1f else .46f)
            .dragLens(LensControl.SLIDER,active=dragging,enabled=enabled){fraction},
        enabled=enabled,valueRange=valueRange,steps=steps,onValueChangeFinished=onValueChangeFinished,
        interactionSource=interaction,
        // Use the native thumb for positioning and accessibility. Its image
        // is the displaced track produced by dragLens in the parent pass.
        thumb={ Spacer(Modifier.size(44.dp,32.dp)) },
        track={state->
            val scale=((state.value-valueRange.start)/(valueRange.endInclusive-valueRange.start)).coerceIn(0f,1f)
            Box(Modifier.fillMaxWidth().height(7.dp).background(Color.White.copy(.22f),capsule)){
                Box(Modifier.fillMaxWidth(scale).fillMaxHeight().background(Color.White.copy(.80f),capsule))
            }
        })
}
