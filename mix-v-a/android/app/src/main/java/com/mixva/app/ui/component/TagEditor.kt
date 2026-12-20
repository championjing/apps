package com.mixva.app.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mixva.app.ui.design.Hint
import com.mixva.app.ui.design.TagChip
import com.mixva.app.ui.theme.M

@Composable
@OptIn(ExperimentalLayoutApi::class)
fun TagEditor(
    allTags: List<String>,
    selected: Set<String>,
    onToggle: (String) -> Unit,
    onAdd: (String) -> Unit,
    emptyText: String = "还没有标签，先建一个",
    hint: String? = null
) {
    Column(Modifier.fillMaxWidth()) {
        FlowRow(
            Modifier.fillMaxWidth().padding(bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (allTags.isEmpty()) Text(emptyText, color = M.Muted, fontSize = 11.sp)
            allTags.forEach { t -> TagChip(t, t in selected) { onToggle(t) } }
        }
        TagAddRow(onAdd)
        if (hint != null) Hint(hint, Modifier.padding(top = 12.dp))
    }
}

@Composable
private fun TagAddRow(onAdd: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(10.dp)).background(M.Surface)
                .border(1.dp, M.Line, RoundedCornerShape(10.dp)).padding(horizontal = 12.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            BasicTextField(
                value = text, onValueChange = { text = it }, singleLine = true,
                textStyle = TextStyle(color = M.Ink, fontSize = 13.sp),
                decorationBox = { inner ->
                    Box {
                        if (text.isEmpty()) Text("新标签名称", color = M.Muted, fontSize = 13.sp)
                        inner()
                    }
                }
            )
        }
        Spacer(Modifier.width(8.dp))
        Box(
            Modifier.height(44.dp).clip(RoundedCornerShape(10.dp)).background(M.Accent)
                .clickable {
                    if (text.isNotBlank()) { onAdd(text); text = "" }
                }.padding(horizontal = 14.dp),
            contentAlignment = Alignment.Center
        ) { Text("添加", color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold) }
    }
}
