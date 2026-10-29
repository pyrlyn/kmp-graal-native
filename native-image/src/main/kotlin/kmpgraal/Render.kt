package kmpgraal

import ChatAppWithScaffold
import ChatMessage
import Message
import SendMessage
import Theme
import Triangle
import User
import UserPic
import androidx.compose.foundation.layout.*
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.jetbrains.skia.EncodedImageFormat
import java.io.File

private fun shot(dir: File, name: String, w: Int = 400, h: Int = 200, frames: Int = 3, content: @Composable () -> Unit) {
    val scene = ImageComposeScene(w, h, Density(1f)) {
        MaterialTheme { Surface(Modifier.fillMaxSize()) { content() } }
    }
    var img = scene.render(0)
    for (i in 1 until frames) img = scene.render(i * 16_000_000L)
    File(dir, "$name.png").writeBytes(img.encodeToData(EncodedImageFormat.PNG)!!.bytes)
    scene.close()
    println("RENDERED $name")
}

// Fixed users/messages so the sample's components render deterministically
// (the sample's own data uses Random and the wall clock).
private val fixedFriend = User("Alex", color = Color(0xFFEA3468), picture = null)
private val fixedMe = User("Me", color = Color(0xFF349BEA), picture = null)

fun renderAll(dir: File) {
    dir.mkdirs()
    // Generic Material components
    shot(dir, "button") { Button(onClick = {}) { Text("Send") } }
    shot(dir, "textfield") { TextField(value = "Hello", onValueChange = {}, label = { Text("Message") }) }
    shot(dir, "checkbox") { Row { Checkbox(checked = true, onCheckedChange = {}); Checkbox(checked = false, onCheckedChange = {}) } }
    shot(dir, "form", h = 300) {
        Column(Modifier.padding(16.dp)) {
            TextField(value = "Ivan", onValueChange = {}, label = { Text("Name") })
            Row { Checkbox(checked = true, onCheckedChange = {}); Text("Subscribe") }
            Button(onClick = {}) { Text("Submit") }
        }
    }
    // Components of the official chat sample (its code, unmodified)
    shot(dir, "sample_SendMessage", w = 500, h = 120) { Theme { SendMessage {} } }
    shot(dir, "sample_ChatMessage_friend", w = 500, h = 160) {
        Theme { ChatMessage(isMyMessage = false, message = Message(fixedFriend, "How's everybody doing today?", 0L, 1L)) }
    }
    shot(dir, "sample_ChatMessage_mine", w = 500, h = 160) {
        Theme { ChatMessage(isMyMessage = true, message = Message(fixedMe, "Hello from Native Image", 0L, 2L)) }
    }
    shot(dir, "sample_UserPic", w = 80, h = 80) { Theme { UserPic(fixedFriend) } }
    shot(dir, "sample_Triangle", w = 40, h = 40) { Theme { Triangle(true, Color(0xFFB634EA)) } }
    // Whole app screen: non-deterministic by design of the sample (Random colors, clock, timed messages)
    shot(dir, "sample_ChatAppWithScaffold", w = 500, h = 800, frames = 5) { ChatAppWithScaffold() }
    renderTetris(dir)
}
