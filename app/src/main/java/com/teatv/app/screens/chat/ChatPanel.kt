package com.teatv.app.ui.screens.chat

import android.content.Context
import android.os.SystemClock
import android.text.InputFilter
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.text.TextWatcher
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.teatv.app.settings.ClientSettingsStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

import com.teatv.app.R

import com.teatv.app.chat.ChatMessage

import com.teatv.app.chat.emotes.Emote

import com.teatv.app.chat.emotes.EmoteBundles

import com.teatv.app.chat.emotes.allEmotesLookup

import com.teatv.app.chat.emotes.buildMessageAnnotated

import com.teatv.app.chat.points.ChannelPointsState

import com.teatv.app.chat.points.PointReward

import com.teatv.app.mod.PinnedMessage

import com.teatv.app.screens.stream.mod.ModSliderAction

import com.teatv.app.screens.stream.mod.ModSliderHelper

import com.teatv.app.screens.stream.mod.PinnedMessageBanner

import com.teatv.app.settings.DefaultReplySettings

import com.teatv.app.settings.ReplySettings

import com.teatv.app.ui.theme.TeaColors

import kotlin.math.exp

import kotlin.math.roundToInt

private data class ChatCommandHint(val name: String, val syntax: String, val desc: String)

private val ALL_CHAT_COMMANDS = listOf(
    ChatCommandHint("/mod", "<user>", "Назначить модератора"),
    ChatCommandHint("/unmod", "<user>", "Снять модератора"),
    ChatCommandHint("/vip", "<user>", "Назначить VIP"),
    ChatCommandHint("/unvip", "<user>", "Снять VIP"),
    ChatCommandHint("/timeout", "<user> [сек]", "Таймаут"),
    ChatCommandHint("/untimeout", "<user>", "Снять таймаут"),
    ChatCommandHint("/ban", "<user> [причина]", "Заблокировать чаттера"),
    ChatCommandHint("/unban", "<user>", "Разблокировать чаттера"),
    ChatCommandHint("/clear", "", "Очистить чат"),
    ChatCommandHint("/slow", "[сек]", "Медленный режим"),
    ChatCommandHint("/slowoff", "", "Выключить медленный режим"),
    ChatCommandHint("/followers", "[мин]", "Режим фолловеров"),
    ChatCommandHint("/followersoff", "", "Выключить режим фолловеров"),
    ChatCommandHint("/subscribers", "", "Режим сабов"),
    ChatCommandHint("/subscribersoff", "", "Выключить режим сабов"),
    ChatCommandHint("/emoteonly", "", "Режим смайлов"),
    ChatCommandHint("/emoteonlyoff", "", "Выключить режим смайлов"),
    ChatCommandHint("/announce", "<текст>", "Цветное объявление"),
    ChatCommandHint("/shield", "", "Режим щита"),
    ChatCommandHint("/commercial", "[30..180]", "Запустить рекламу"),
    ChatCommandHint("/color", "<цвет>", "Цвет ника в чате"),
    ChatCommandHint("/help", "", "Справка по командам")
)

@Composable

fun ChatPanel(

    messages: List<ChatMessage>,

    onSend: (String, String?) -> Unit,

    emotes: EmoteBundles,

    badges: Map<String, String>,

    points: ChannelPointsState?,

    onRefreshPoints: () -> Unit,

    onRedeemReward: (PointReward, String?) -> Unit,

    onPickEmote: (Emote) -> Unit,

    onToggleFavoriteEmote: (Emote) -> Boolean = { false },

    categoryOrder: List<String> = emptyList(),

    isBot: Boolean, onBotToggle: (Boolean) -> Unit,

    modifier: Modifier = Modifier,

    readOnly: Boolean = false,

    fontSizeStep: Int = 3,

    splitMessagesEnabled: Boolean = true,

    replySettings: ReplySettings = DefaultReplySettings,

    isModerator: Boolean = false,

    isOwner: Boolean = false,

    modSwipeRequiresSelection: Boolean = true,

    selectedMessageId: String? = null,

    pinnedMessage: PinnedMessage? = null,

    onMessageLongPress: ((ChatMessage) -> Unit)? = null,

    onModSliderAction: ((ChatMessage, ModSliderAction) -> Unit)? = null,

    onHidePinnedMessage: () -> Unit = {},

    onUnpinMessage: () -> Unit = {},

    onUserClick: ((ChatMessage) -> Unit)? = null,

    onBottomPanelVisibilityChange: (Boolean) -> Unit = {}

) {

    var editTextInstance by remember { mutableStateOf<EditText?>(null) }

    var hasInputText by remember { mutableStateOf(false) }

    var showEmotes by remember { mutableStateOf(false) }

    var switchingToKeyboard by remember { mutableStateOf(false) }

    LaunchedEffect(showEmotes) {
        onBottomPanelVisibilityChange(showEmotes)
    }

    var showPoints by remember { mutableStateOf(false) }

    var replyTo by remember { mutableStateOf<ChatMessage?>(null) }

    val lookup = remember(emotes) { allEmotesLookup(emotes) }

    val fontSizeSp = remember(fontSizeStep) { 10f + (fontSizeStep.coerceIn(1, 5) - 1) * 2f }

    val context = LocalContext.current

    val haptic = LocalHapticFeedback.current

    val clientSettingsStore = remember(context) { ClientSettingsStore(context) }

    var keepEmotePanelOpen by remember { mutableStateOf(clientSettingsStore.keepEmotePanelOpen) }

    var currentInputText by remember { mutableStateOf("") }

    var inputCursorPos by remember { mutableStateOf(0) }

    val commandSuggestions = remember(currentInputText) {
        if (currentInputText.startsWith("/")) {
            val cmdPrefix = currentInputText.substringBefore(" ").lowercase()
            if (!currentInputText.contains(" ")) {
                ALL_CHAT_COMMANDS.filter { it.name.startsWith(cmdPrefix) }
            } else emptyList()
        } else emptyList()
    }

    val streamChatters = remember(messages) {
        val list = mutableListOf<String>()
        messages.asReversed().forEach { m ->
            val name = m.sender.trim()
            if (name.isNotBlank() && !list.any { it.equals(name, ignoreCase = true) }) {
                list.add(name)
            }
            val login = m.senderLogin?.trim()
            if (!login.isNullOrBlank() && !list.any { it.equals(login, ignoreCase = true) }) {
                list.add(login)
            }
        }
        list
    }

    val userSuggestions = remember(currentInputText, inputCursorPos, streamChatters) {
        val safeLen = inputCursorPos.coerceIn(0, currentInputText.length)
        val prefix = currentInputText.take(safeLen)
        val lastAt = prefix.lastIndexOf('@')
        if (lastAt >= 0 && (lastAt == 0 || prefix[lastAt - 1].isWhitespace())) {
            val query = prefix.substring(lastAt + 1)
            if (!query.contains(" ")) {
                streamChatters.filter { it.startsWith(query, ignoreCase = true) }.take(8)
            } else emptyList()
        } else emptyList()
    }

    val listState = rememberLazyListState()

    val scope = rememberCoroutineScope()

    var autoScroll by remember { mutableStateOf(true) }

    BackHandler(enabled = showEmotes) {
        switchingToKeyboard = false
        showEmotes = false
    }

    val performSend = {

        editTextInstance?.let { et ->

            val raw = getRawTextWithEmotes(et.text)

            if (raw.isNotBlank()) {

                val sendText = if (!splitMessagesEnabled && raw.length > 500) {

                    raw.take(500).trim()

                } else {

                    raw.trim()

                }

                val replyId = if (replySettings.repliesEnabled) replyTo?.id else null

                onSend(sendText, replyId)

                et.text?.clear()

                currentInputText = ""

                inputCursorPos = 0

                replyTo = null

                val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager

                imm?.hideSoftInputFromWindow(et.windowToken, 0)

                if (!keepEmotePanelOpen) {
                    switchingToKeyboard = false
                    showEmotes = false
                }

                et.clearFocus()

                autoScroll = true

                scope.launch {

                    if (messages.isNotEmpty()) {

                        listState.scrollToItem(messages.size - 1)

                    }

                    delay(100)

                    if (messages.isNotEmpty()) {

                        listState.animateScrollToItem(messages.size - 1)

                    }

                }

            }

        }

    }

    Column(

        modifier = modifier

            .fillMaxSize()

            .background(TeaColors.ChatBg)

    ) {

        // Плашка закреплённого сообщения сверху чата

        var hiddenForMe by remember(pinnedMessage?.id) { mutableStateOf(false) }

        if (pinnedMessage != null && !hiddenForMe) {

            PinnedMessageBanner(

                message = pinnedMessage,

                isModerator = isModerator,

                onHideForMe = {

                    hiddenForMe = true

                    onHidePinnedMessage()

                },

                onUnpin = onUnpinMessage

            )

        }

        val lastVisibleItemIndex by remember {

            derivedStateOf {

                listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1

            }

        }

        val isAtBottom by remember {

            derivedStateOf {

                val total = listState.layoutInfo.totalItemsCount

                if (total <= 1) true

                else lastVisibleItemIndex >= total - 1

            }

        }

        // Отслеживаем действия пользователя:

        // Если пользователь свайпнул чат пальцем вверх — отключаем автоскролл.

        // Если долистал обратно до самого низа — включаем автоскролл обратно.

        LaunchedEffect(isAtBottom, listState.isScrollInProgress) {

            if (isAtBottom) {

                autoScroll = true

            } else if (listState.isScrollInProgress) {

                autoScroll = false

            }

        }

        // Автоскролл к новому сообщению, когда autoScroll активен.

        // Отслеживаем по ID последнего сообщения, чтобы скролл работал ВСЕГДА, даже после превышения лимита окна сообщений!

        val lastMessageId = messages.lastOrNull()?.id

        val viewportHeightPx by remember {
            derivedStateOf { listState.layoutInfo.viewportSize.height }
        }

        LaunchedEffect(lastMessageId, viewportHeightPx) {

            if (messages.isNotEmpty() && autoScroll) {

                listState.scrollToItem(messages.size - 1)

            }

        }

        val showScrollToBottom by remember {

            derivedStateOf {

                !isAtBottom && !autoScroll

            }

        }

        Box(

            modifier = Modifier

                .weight(1f)

                .fillMaxWidth()

        ) {

            LazyColumn(

                state = listState,

                modifier = Modifier

                    .fillMaxSize()

                    .padding(horizontal = 10.dp, vertical = 4.dp)

            ) {

                items(messages, key = { it.id }) { m ->

                    val isSelected = m.id == selectedMessageId

                    if (readOnly) {

                        MessageRow(

                            m = m,

                            lookup = lookup,

                            badgeMap = badges,

                            fontSizeSp = fontSizeSp,

                            replySettings = replySettings,

                            isModerator = false,

                            isSelected = isSelected,

                            onLongPress = { onMessageLongPress?.invoke(m) },

                            onModAction = {},

                            onReply = {},

                            onUserClick = { onUserClick?.invoke(m) }

                        )

                    } else {

                        MessageRow(

                            m = m,

                            lookup = lookup,

                            badgeMap = badges,

                            fontSizeSp = fontSizeSp,

                            replySettings = replySettings,

                            isModerator = isModerator,

                            modSwipeRequiresSelection = modSwipeRequiresSelection,

                            isSelected = isSelected,

                            onLongPress = { onMessageLongPress?.invoke(m) },

                            onModAction = { action -> onModSliderAction?.invoke(m, action) },

                            onReply = { replyTo = m },

                            onUserClick = { onUserClick?.invoke(m) }

                        )

                    }

                }

            }

            androidx.compose.animation.AnimatedVisibility(

                visible = showScrollToBottom,

                enter = fadeIn() + slideInVertically { it / 2 },

                exit = fadeOut() + slideOutVertically { it / 2 },

                modifier = Modifier

                    .align(Alignment.BottomCenter)

                    .padding(bottom = 8.dp)

            ) {

                Row(

                    modifier = Modifier

                        .clip(RoundedCornerShape(16.dp))

                        .background(TeaColors.Surface.copy(alpha = 0.95f))

                        .clickable {

                            autoScroll = true

                            scope.launch {

                                if (messages.isNotEmpty()) {

                                    listState.animateScrollToItem(messages.size - 1)

                                }

                            }

                        }

                        .padding(horizontal = 12.dp, vertical = 6.dp),

                    verticalAlignment = Alignment.CenterVertically

                ) {

                    Icon(

                        painter = painterResource(R.drawable.ic_arrow_down),

                        contentDescription = "Вниз",

                        tint = TeaColors.Accent,

                        modifier = Modifier.size(14.dp)

                    )

                    Spacer(modifier = Modifier.width(4.dp))

                    Text(

                        text = "Вниз",

                        color = TeaColors.TextPrimary,

                        fontSize = 11.sp,

                        fontWeight = FontWeight.SemiBold

                    )

                }

            }

        }

        if (!readOnly) {

            if (replySettings.repliesEnabled) {

                replyTo?.let { r ->

                    Row(

                        verticalAlignment = Alignment.CenterVertically,

                        modifier = Modifier

                            .fillMaxWidth()

                            .padding(horizontal = 10.dp)

                            .background(TeaColors.Surface, RoundedCornerShape(8.dp))

                            .padding(horizontal = 10.dp, vertical = 4.dp)

                    ) {

                        Text(

                            text = "↪ @${r.sender}: ${r.text.take(48)}",

                            color = TeaColors.TextSecondary,

                            fontSize = 11.sp,

                            modifier = Modifier.weight(1f)

                        )

                        IconButton(onClick = { replyTo = null }, modifier = Modifier.size(24.dp)) {

                            Text("✕", color = TeaColors.TextSecondary, fontSize = 12.sp)

                        }

                    }

                }

            }

            androidx.compose.animation.AnimatedVisibility(
                visible = commandSuggestions.isNotEmpty() || userSuggestions.isNotEmpty(),
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 3.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (commandSuggestions.isNotEmpty()) {
                        items(commandSuggestions, key = { it.name }) { cmd ->
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(TeaColors.Surface)
                                    .border(1.dp, TeaColors.Accent.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                                    .clickable {
                                        editTextInstance?.let { et ->
                                            et.editableText?.let { BaseInputConnection.removeComposingSpans(it) }
                                            et.setText("${cmd.name} ")
                                            val newLen = cmd.name.length + 1
                                            et.setSelection(newLen)
                                            currentInputText = "${cmd.name} "
                                            inputCursorPos = newLen
                                            (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
                                                ?.restartInput(et)
                                        }
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(cmd.name, color = TeaColors.Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                if (cmd.syntax.isNotBlank()) {
                                    Text(" ${cmd.syntax}", color = TeaColors.TextSecondary, fontSize = 11.sp)
                                }
                                Text(" • ${cmd.desc}", color = TeaColors.TextSecondary.copy(alpha = 0.75f), fontSize = 11.sp, maxLines = 1)
                            }
                        }
                    } else if (userSuggestions.isNotEmpty()) {
                        items(userSuggestions, key = { it }) { username ->
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(TeaColors.Surface)
                                    .border(1.dp, TeaColors.Accent.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                                    .clickable {
                                        val et = editTextInstance
                                        val cur = et?.text
                                        if (et != null && cur != null) {
                                            val hadComposing = cur.getSpans(0, cur.length, Any::class.java).any {
                                                (cur.getSpanFlags(it) and android.text.Spanned.SPAN_COMPOSING) != 0
                                            }
                                            if (hadComposing) BaseInputConnection.removeComposingSpans(cur)
                                            val safeLen = inputCursorPos.coerceIn(0, cur.length)
                                            val prefix = cur.toString().take(safeLen)
                                            val lastAt = prefix.lastIndexOf('@')
                                            if (lastAt >= 0) {
                                                val queryLen = safeLen - lastAt - 1
                                                val replaceWith = "@$username "
                                                cur.replace(lastAt, lastAt + 1 + queryLen, replaceWith)
                                                val newPos = (lastAt + replaceWith.length).coerceIn(0, cur.length)
                                                et.setSelection(newPos)
                                                currentInputText = cur.toString()
                                                inputCursorPos = newPos
                                                if (hadComposing) {
                                                    (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
                                                        ?.restartInput(et)
                                                }
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            }
                                        }
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("@", color = TeaColors.Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                Text(username, color = TeaColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }

            Row(

                verticalAlignment = Alignment.CenterVertically,

                modifier = Modifier

                    .fillMaxWidth()

                    .padding(horizontal = 10.dp, vertical = 6.dp)

                    .defaultMinSize(minHeight = 42.dp)

                    .heightIn(max = 112.dp)

                    .background(

                        Brush.horizontalGradient(

                            listOf(

                                TeaColors.Surface,

                                TeaColors.Surface,

                                TeaColors.Accent.copy(alpha = 0.12f)

                            )

                        ),

                        RoundedCornerShape(21.dp)

                    )

                    .padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp)

            ) {

                if (points != null && points.rewards.isNotEmpty()) {

                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .clickable {
                                showPoints = true
                                onRefreshPoints()
                            },
                        contentAlignment = Alignment.Center
                    ) {

                        PointIcon(points.iconUrl, 20)

                    }

                }

                AndroidView(

                    modifier = Modifier

                        .weight(1f)

                        .padding(horizontal = 6.dp),

                    factory = { ctx ->

                        val d = ctx.resources.displayMetrics.density

                        object : EditText(ctx) {

                            private var inImeEdit = false
                            private var imeBatchDepth = 0
                            private var lastKnownTextLen = 0
                            private var lastUserMoveAt = 0L
                            private var lastUserMovePos = -1
                            private var lastUserGuardAt = 0L

                            override fun onSelectionChanged(selStart: Int, selEnd: Int) {
                                super.onSelectionChanged(selStart, selEnd)
                                val curLen = text?.length ?: 0
                                if (!inImeEdit && imeBatchDepth == 0 && curLen == lastKnownTextLen && selStart >= 0 && selStart == selEnd) {
                                    // Защита от автопрыжка клавиатур (например, Microsoft SwiftKey)
                                    // в конец слова сразу после ручного тапа или перетаскивания каретки.
                                    lastUserMoveAt = SystemClock.uptimeMillis()
                                    lastUserMovePos = selStart
                                }
                                lastKnownTextLen = curLen
                                if (selStart >= 0 && inputCursorPos != selStart) {
                                    inputCursorPos = selStart
                                }
                            }

                            override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
                                val outer = this
                                val conn = super.onCreateInputConnection(outAttrs) ?: return null
                                outAttrs.imeOptions = outAttrs.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION.inv()
                                return object : InputConnectionWrapper(conn, false) {
                                    private inline fun <T> runImeEdit(block: () -> T): T {
                                        lastUserMoveAt = 0L
                                        lastUserGuardAt = 0L
                                        inImeEdit = true
                                        return try {
                                            block()
                                        } finally {
                                            inImeEdit = false
                                            lastKnownTextLen = outer.text?.length ?: 0
                                        }
                                    }

                                    override fun beginBatchEdit(): Boolean {
                                        imeBatchDepth++
                                        return super.beginBatchEdit()
                                    }

                                    override fun endBatchEdit(): Boolean {
                                        return try {
                                            super.endBatchEdit()
                                        } finally {
                                            if (imeBatchDepth > 0) imeBatchDepth--
                                            lastKnownTextLen = outer.text?.length ?: 0
                                        }
                                    }

                                    override fun finishComposingText(): Boolean {
                                        inImeEdit = true
                                        return try {
                                            super.finishComposingText()
                                        } finally {
                                            inImeEdit = false
                                        }
                                    }

                                    override fun setSelection(start: Int, end: Int): Boolean {
                                        val now = SystemClock.uptimeMillis()
                                        val curLen = outer.text?.length ?: 0
                                        if (start == end && lastUserMoveAt > 0L && (now - lastUserMoveAt) < 250L &&
                                            lastUserMovePos in 0..curLen && start != lastUserMovePos
                                        ) {
                                            val keep = lastUserMovePos
                                            lastUserMoveAt = 0L
                                            lastUserGuardAt = now
                                            outer.post {
                                                val len = outer.text?.length ?: 0
                                                val safe = keep.coerceIn(0, len)
                                                inImeEdit = true
                                                try {
                                                    if (outer.selectionStart != safe || outer.selectionEnd != safe) {
                                                        outer.setSelection(safe)
                                                    }
                                                } finally {
                                                    inImeEdit = false
                                                }
                                                (outer.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
                                                    ?.updateSelection(outer, safe, safe, -1, -1)
                                            }
                                            return true
                                        }
                                        inImeEdit = true
                                        return try {
                                            super.setSelection(start, end)
                                        } finally {
                                            inImeEdit = false
                                        }
                                    }

                                    override fun setComposingRegion(start: Int, end: Int): Boolean {
                                        val now = SystemClock.uptimeMillis()
                                        val curSel = outer.selectionStart
                                        val isMidWord = curSel == outer.selectionEnd && curSel in (start + 1) until end
                                        val recentMove = (now - lastUserGuardAt) < 250L || (lastUserMoveAt > 0L && (now - lastUserMoveAt) < 250L)
                                        if (recentMove && isMidWord) {
                                            outer.post {
                                                val len = outer.text?.length ?: 0
                                                val safe = curSel.coerceIn(0, len)
                                                (outer.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
                                                    ?.updateSelection(outer, safe, safe, -1, -1)
                                            }
                                            return true
                                        }
                                        return super.setComposingRegion(start, end)
                                    }

                                    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean =
                                        runImeEdit { super.setComposingText(text, newCursorPosition) }

                                    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean =
                                        runImeEdit { super.commitText(text, newCursorPosition) }

                                    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean =
                                        runImeEdit { super.deleteSurroundingText(beforeLength, afterLength) }
                                }
                            }

                        }.apply {

                            setBackground(null)

                            includeFontPadding = false

                            gravity = Gravity.CENTER_VERTICAL or Gravity.START

                            minHeight = (34 * d).toInt()

                            val pxPadH = (4 * d).toInt()

                            val pxPadV = (4 * d).toInt()

                            setPadding(pxPadH, pxPadV, pxPadH, pxPadV)

                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)

                            setTextColor(TeaColors.TextPrimary.toArgb())

                            setHintTextColor(TeaColors.TextSecondary.toArgb())

                            hint = "Сообщение"

                            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES

                            isSingleLine = false

                            setHorizontallyScrolling(false)

                            maxLines = 4

                            isFocusable = true

                            isFocusableInTouchMode = true

                            isCursorVisible = true

                            val cursorWidth = (2 * d).toInt().coerceAtLeast(2)

                            textCursorDrawable = android.graphics.drawable.GradientDrawable().apply {

                                shape = android.graphics.drawable.GradientDrawable.RECTANGLE

                                setColor(TeaColors.Accent.toArgb())

                                setSize(cursorWidth, -1)

                            }

                            imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_EXTRACT_UI

                            tag = splitMessagesEnabled

                            if (!splitMessagesEnabled) {

                                filters = arrayOf(InputFilter.LengthFilter(500))

                            }

                            setOnEditorActionListener { _, actionId, event ->

                                if (actionId == EditorInfo.IME_ACTION_SEND ||

                                    (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)

                                ) {

                                    performSend()

                                    true

                                } else {

                                    false

                                }

                            }

                            setOnFocusChangeListener { v, hasFocus ->

                                if (hasFocus) {

                                    showPoints = false

                                    if (showEmotes && !switchingToKeyboard) {
                                        switchingToKeyboard = true
                                        val imm = v.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                                        imm?.showSoftInput(v, 0)
                                    }

                                }

                            }

                            setOnClickListener { v ->

                                showPoints = false

                                if (showEmotes && !switchingToKeyboard) {
                                    switchingToKeyboard = true
                                    val imm = v.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                                    imm?.showSoftInput(v, 0)
                                }

                            }

                            addTextChangedListener(object : TextWatcher {

                                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}

                                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}

                                override fun afterTextChanged(s: android.text.Editable?) {

                                    val hasText = !s.isNullOrBlank()

                                    if (hasInputText != hasText) {

                                        hasInputText = hasText

                                    }

                                    val str = s?.toString().orEmpty()

                                    if (currentInputText != str) {
                                        currentInputText = str
                                    }

                                    val sel = selectionStart.coerceAtLeast(0)
                                    if (inputCursorPos != sel) {
                                        inputCursorPos = sel
                                    }

                                }

                            })

                            editTextInstance = this

                        }

                    },

                    update = { et ->

                        val textColor = TeaColors.TextPrimary.toArgb()

                        if (et.currentTextColor != textColor) {

                            et.setTextColor(textColor)

                        }

                        val hintColor = TeaColors.TextSecondary.toArgb()

                        if (et.currentHintTextColor != hintColor) {

                            et.setHintTextColor(hintColor)

                        }

                        if (et.tag != splitMessagesEnabled) {

                            et.tag = splitMessagesEnabled

                            et.filters = if (!splitMessagesEnabled) {
                                arrayOf(InputFilter.LengthFilter(500))
                            } else {
                                emptyArray()
                            }

                        }

                    }

                )

                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(if (showEmotes && !switchingToKeyboard) TeaColors.Accent.copy(alpha = 0.18f) else Color.Transparent)
                        .clickable {
                            showPoints = false
                            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                            val et = editTextInstance
                            if (showEmotes && !switchingToKeyboard) {
                                switchingToKeyboard = true
                                et?.let {
                                    it.requestFocus()
                                    imm?.showSoftInput(it, 0)
                                }
                            } else {
                                switchingToKeyboard = false
                                showEmotes = true
                                et?.let { imm?.hideSoftInputFromWindow(it.windowToken, 0) }
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {

                    Icon(

                        painter = painterResource(R.drawable.ic_emote),

                        contentDescription = "Смайлы",

                        tint = TeaColors.Accent,

                        modifier = Modifier.size(21.dp)

                    )

                }

                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .clickable { performSend() },
                    contentAlignment = Alignment.Center
                ) {

                    Icon(

                        painter = painterResource(R.drawable.ic_send),

                        contentDescription = "Отправить",

                        tint = if (hasInputText) TeaColors.Accent else TeaColors.Accent.copy(alpha = 0.5f),

                        modifier = Modifier.size(20.dp)

                    )

                }

            }

            ChatBottomDockSpacer(
                showEmotes = showEmotes,
                switchingToKeyboard = switchingToKeyboard,
                onFinishedSwitchingToKeyboard = {
                    switchingToKeyboard = false
                    showEmotes = false
                },
                emotes = emotes,
                categoryOrder = categoryOrder,
                keepEmotePanelOpen = keepEmotePanelOpen,
                onKeepOpenChange = {
                    keepEmotePanelOpen = it
                    clientSettingsStore.keepEmotePanelOpen = it
                },
                onPickEmote = { e ->
                    editTextInstance?.let { et ->
                        insertEmoteIntoEditText(et, e, context)
                    }
                    onPickEmote(e)
                },
                onToggleFavoriteEmote = onToggleFavoriteEmote,
                onDismissEmotes = {
                    switchingToKeyboard = false
                    showEmotes = false
                }
            )

        } else {

            Box(

                modifier = Modifier

                    .fillMaxWidth()

                    .padding(horizontal = 10.dp, vertical = 8.dp)

                    .height(40.dp)

                    .background(TeaColors.Surface.copy(alpha = 0.4f), RoundedCornerShape(20.dp)),

                contentAlignment = Alignment.Center

            ) {

                Text(

                    "Чат в режиме чтения",

                    color = TeaColors.TextSecondary.copy(alpha = 0.7f),

                    fontSize = 12.sp

                )

            }

        }

    }

    if (showPoints && points != null) {

        PointsPanel(

            state = points,

            onRedeem = { r, input -> onRedeemReward(r, input) },

            isBot = isBot, onBotToggle = onBotToggle,

            isOwner = isOwner,

            onDismiss = { showPoints = false }

        )

    }

}

@Composable
private fun ChatBottomDockSpacer(
    showEmotes: Boolean,
    switchingToKeyboard: Boolean,
    onFinishedSwitchingToKeyboard: () -> Unit,
    emotes: EmoteBundles,
    categoryOrder: List<String>,
    keepEmotePanelOpen: Boolean,
    onKeepOpenChange: (Boolean) -> Unit,
    onPickEmote: (Emote) -> Unit,
    onToggleFavoriteEmote: (Emote) -> Boolean,
    onDismissEmotes: () -> Unit
) {
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val navBottomPx = WindowInsets.navigationBars.getBottom(density)
    val imeRawPx = WindowInsets.ime.getBottom(density)
    val imeDp = with(density) { (imeRawPx - navBottomPx).coerceAtLeast(0).toDp() }

    var rememberedImeDp by remember(configuration.orientation) { mutableStateOf(300.dp) }
    if (!showEmotes && !switchingToKeyboard && imeDp > 200.dp) {
        rememberedImeDp = maxOf(rememberedImeDp, imeDp)
    }

    val maxPanelDp = (configuration.screenHeightDp * 0.44f).dp.coerceAtLeast(180.dp)
    val dockHeightDp = rememberedImeDp.coerceIn(220.dp, maxPanelDp)

    LaunchedEffect(switchingToKeyboard, imeDp, dockHeightDp) {
        if (switchingToKeyboard) {
            if (imeDp >= dockHeightDp * 0.85f) {
                onFinishedSwitchingToKeyboard()
            } else {
                delay(450)
                onFinishedSwitchingToKeyboard()
            }
        }
    }

    val wantPanelSpace = showEmotes || switchingToKeyboard
    val targetEmoteDp = if (wantPanelSpace) dockHeightDp else 0.dp
    val animatedEmoteDp by animateDpAsState(
        targetValue = targetEmoteDp,
        animationSpec = if (imeDp > 80.dp) {
            androidx.compose.animation.core.snap()
        } else {
            androidx.compose.animation.core.tween(durationMillis = 180)
        },
        label = "emoteDockHeight"
    )

    val containerHeightDp = maxOf(imeDp, animatedEmoteDp)
    if (containerHeightDp > 0.dp || showEmotes) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(containerHeightDp)
        ) {
            if (showEmotes && (!switchingToKeyboard || imeDp < 24.dp)) {
                EmotePanel(
                    bundles = emotes,
                    categoryOrder = categoryOrder,
                    keepOpen = keepEmotePanelOpen,
                    onKeepOpenChange = onKeepOpenChange,
                    onPick = onPickEmote,
                    onToggleFavorite = onToggleFavoriteEmote,
                    onDismiss = onDismissEmotes,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}

/**

 * Строка чата:

 * - Свайп влево = реплай (с резиновым сопротивлением)

 * - Свайп вправо = модераторский слайдер 7TV (Удалить -> 1с -> 10м -> 1ч -> 24ч -> Бан)

 * - Долгий тап = выделение пользователя благородным бордовым цветом (#5A1E28)

 */

@Composable

private fun MessageRow(

    m: ChatMessage,

    lookup: Map<String, Emote>,

    badgeMap: Map<String, String>,

    fontSizeSp: Float,

    replySettings: ReplySettings,

    isModerator: Boolean = false,

    modSwipeRequiresSelection: Boolean = true,

    isSelected: Boolean = false,

    onLongPress: () -> Unit = {},

    onModAction: (ModSliderAction) -> Unit = {},

    onReply: (ChatMessage) -> Unit,

    onUserClick: () -> Unit = {}

) {

    val density = LocalDensity.current

    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current

    var drag by remember { mutableFloatStateOf(0f) }

    var currentModAction by remember { mutableStateOf(ModSliderAction.NONE) }

    val canModSwipe = if (modSwipeRequiresSelection) isModerator && isSelected else isModerator

    val isReply = m.replyToId != null

    val shownReply = dampDrag(drag)

    val hasTriggerWord = remember(m.text, replySettings.triggerWords) {

        if (replySettings.triggerWords.isEmpty()) false

        else replySettings.triggerWords.any { word -> m.text.contains(word, ignoreCase = true) }

    }

    val rowBackground = when {

        isSelected -> TeaColors.ModHighlight

        hasTriggerWord -> replySettings.highlightColor.copy(alpha = replySettings.highlightAlpha)

        isReply -> TeaColors.Surface.copy(alpha = 0.5f)

        else -> Color.Transparent

    }

    val trackBg = when {

        canModSwipe && drag > 0f && currentModAction != ModSliderAction.NONE ->

            currentModAction.color.copy(alpha = 0.22f)

        drag != 0f -> TeaColors.Surface.copy(alpha = 0.55f)

        else -> Color.Transparent

    }

    val (ann, inline) = remember(m.id, lookup, badgeMap, fontSizeSp, m.twitchEmotes) {

        buildMessageAnnotated(

            m.sender,

            nickColor(m.color),

            m.text,

            TeaColors.TextPrimary,

            lookup,

            badgeUrls = m.badges.mapNotNull { badgeMap[it] },

            fontSizeSp = fontSizeSp,

            messageEmotes = m.twitchEmotes

        )

    }

    var textLayoutResult by remember { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }

    Box(

        modifier = Modifier

            .fillMaxWidth()

            .defaultMinSize(minHeight = if (drag != 0f) 34.dp else 0.dp)

            .background(trackBg, RoundedCornerShape(6.dp))

    ) {

        // Иконка реплая справа при свайпе влево

        if (replySettings.repliesEnabled && drag < 0f) {

            Text(

                text = "↪",

                color = TeaColors.Accent,

                fontSize = 18.sp,

                fontWeight = FontWeight.ExtraBold,

                modifier = Modifier

                    .align(Alignment.CenterEnd)

                    .padding(end = 12.dp)

                    .alpha((shownReply / 120f).coerceIn(0f, 1f))

            )

        }

        // Всплывающий бейдж действия при модераторском свайпе вправо (7TV)

        // Расположен в открывающемся слева слоте: центрирован по вертикали и никогда не обрезается!

        if (canModSwipe && drag > 0f && currentModAction != ModSliderAction.NONE) {

            Row(

                modifier = Modifier

                    .align(Alignment.CenterStart)

                    .padding(start = 10.dp)

                    .background(currentModAction.color, RoundedCornerShape(8.dp))

                    .padding(horizontal = 10.dp, vertical = 4.dp),

                verticalAlignment = Alignment.CenterVertically

            ) {

                Text(

                    text = "${currentModAction.iconEmoji} ${currentModAction.title}",

                    color = Color.White,

                    fontSize = 12.sp,

                    fontWeight = FontWeight.Bold

                )

            }

        }

        // Область свайпа и долгого тапа

        val tightThresholdPx = with(density) { 35.dp.toPx() }

        Box(

            modifier = Modifier

                .fillMaxWidth()

                .graphicsLayer {

                    translationX = if (drag < 0f) {

                        if (replySettings.repliesEnabled) -shownReply else 0f

                    } else {

                        if (canModSwipe) {

                            // "Тугой" свайп: до 35dp сдвиг едва заметен (сопротивление 0.22f),

                            // чтобы ползунок не дергался при вертикальном скролле чата

                            if (drag < tightThresholdPx) drag * 0.22f

                            else (tightThresholdPx * 0.22f) + (drag - tightThresholdPx) * 0.85f

                        } else 0f

                    }

                }

                .pointerInput(m.id, canModSwipe, replySettings.repliesEnabled) {

                    val maxLeftPx = if (replySettings.repliesEnabled) with(density) { (-160).dp.toPx() } else 0f

                    val maxRightPx = if (canModSwipe) with(density) { 320.dp.toPx() } else 0f

                    detectHorizontalDragGestures(

                        onDragEnd = {

                            if (drag < 0f && -drag > 120f && replySettings.repliesEnabled) {

                                onReply(m)

                            } else if (drag > 0f && canModSwipe) {

                                val dragDp = with(density) { drag.toDp() }

                                val action = ModSliderHelper.resolveAction(dragDp)

                                if (action != ModSliderAction.NONE) {

                                    onModAction(action)

                                }

                            }

                            drag = 0f

                            currentModAction = ModSliderAction.NONE

                        },

                        onDragCancel = {

                            drag = 0f

                            currentModAction = ModSliderAction.NONE

                        }

                    ) { change, amount ->

                        val newDrag = drag + amount

                        drag = newDrag.coerceIn(maxLeftPx, maxRightPx)

                        // Не блокируем вертикальный скролл чата, пока смещение незначительно (< 24px)

                        if (kotlin.math.abs(drag) > 24f) {

                            change.consume()

                        }

                        // Пересчёт текущей ступени 7TV и виброотклик

                        if (drag > 0f && canModSwipe) {

                            val dragDp = with(density) { drag.toDp() }

                            val action = ModSliderHelper.resolveAction(dragDp)

                            if (action != currentModAction) {

                                currentModAction = action

                                if (action != ModSliderAction.NONE) {

                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)

                                }

                            }

                        }

                    }

                }

                .pointerInput(m.id) {

                    detectTapGestures(

                        onDoubleTap = {

                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager

                            val clip = android.content.ClipData.newPlainText("chat_message", m.text)

                            clipboard?.setPrimaryClip(clip)

                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)

                            android.widget.Toast.makeText(context, "Сообщение скопировано", android.widget.Toast.LENGTH_SHORT).show()

                        },

                        onTap = { offset ->

                            textLayoutResult?.let { layout ->

                                val charOffset = layout.getOffsetForPosition(offset)

                                val nickAnn = ann.getStringAnnotations("NICKNAME", charOffset, charOffset).firstOrNull()

                                if (nickAnn != null) {

                                    onUserClick()

                                }

                            }

                        },

                        onLongPress = { onLongPress() }

                    )

                }

                .background(

                    rowBackground,

                    if (rowBackground != Color.Transparent) RoundedCornerShape(6.dp) else androidx.compose.ui.graphics.RectangleShape

                )

                .padding(vertical = 1.dp, horizontal = 4.dp)

        ) {

            Column {

                if (!m.redemptionTitle.isNullOrBlank()) {

                    Row(verticalAlignment = Alignment.CenterVertically) {

                        PointIcon(m.redemptionIcon, 18)

                        Text(

                            text = "${m.sender} redeemed ${m.redemptionTitle}",

                            color = TeaColors.Accent,

                            fontSize = (fontSizeSp - 3f).coerceAtLeast(9f).sp,

                            fontWeight = FontWeight.SemiBold,

                            modifier = Modifier.padding(start = 6.dp)

                        )

                    }

                }

                if (!m.replyToName.isNullOrBlank()) {

                    Text(

                        text = "↪ @${m.replyToName}",

                        color = TeaColors.TextSecondary,

                        fontSize = (fontSizeSp - 4f).coerceAtLeast(8f).sp

                    )

                }

                Text(

                    text = ann,

                    inlineContent = inline,

                    onTextLayout = { textLayoutResult = it }

                )

            }

        }

    }

}

/** Резиновое сопротивление: чем дальше тянем, тем тяжелее идёт. */

private fun dampDrag(raw: Float, limit: Float = 220f): Float {

    val x = -raw.coerceAtMost(0f)

    return limit * (1f - exp(-x / limit))

}

private fun nickColor(hex: String): Color = try {

    if (hex.isBlank()) TeaColors.Accent else Color(android.graphics.Color.parseColor(hex))

} catch (_: Exception) {

    TeaColors.Accent

}
