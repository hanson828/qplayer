package dev.t1m3.qplayer.app.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText as ComposeBasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import dev.t1m3.qplayer.app.components.coverModel
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import dev.t1m3.qplayer.app.bridge.LyricsState
import dev.t1m3.qplayer.app.bridge.PlayerBridge
import dev.t1m3.qplayer.app.bridge.SongCommentItem
import dev.t1m3.qplayer.app.bridge.SongCommentRepliesState
import dev.t1m3.qplayer.app.components.ButtonType
import dev.t1m3.qplayer.app.components.CoverImage
import dev.t1m3.qplayer.app.components.EmptyState
import dev.t1m3.qplayer.app.components.GlyphIconButton
import dev.t1m3.qplayer.app.components.MiuixButton
import dev.t1m3.qplayer.app.components.collectDerived
import dev.t1m3.qplayer.app.design.BasicText
import dev.t1m3.qplayer.app.design.Glyph
import dev.t1m3.qplayer.app.design.LocalUiFontFamily
import dev.t1m3.qplayer.app.design.PlaybackDockedSheet
import dev.t1m3.qplayer.app.design.PlaybackPanelChip
import dev.t1m3.qplayer.app.design.PlaybackPanelDivider
import dev.t1m3.qplayer.app.design.Ui
import dev.t1m3.qplayer.app.design.uiText
import dev.t1m3.qplayer.app.pages.detail.LoadingIndicator
import dev.t1m3.qplayer.app.shell.BackPriority
import dev.t1m3.qplayer.app.shell.ShellBackHandler
import top.yukonga.miuix.kmp.blur.Backdrop

private data class CommentReplyTarget(
    val commentId: String,
    val rootCommentId: String,
    val author: String,
)

/**
 * Song comments overlay (`SongCommentsPanel.qml`) inside [LyricOverlay]:
 * - Landscape: docked flush to the top, right, and bottom edges with left corners rounded
 *   and the header padded below [topPad].
 * - Portrait: floating bottom sheet with top corners rounded.
 */
@Composable
fun SongCommentsPanel(
    bridge: PlayerBridge,
    lyrics: LyricsState,
    topPad: Dp,
    bottomInset: Dp,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    backdrop: Backdrop? = null,
    anchorX: Dp? = null,
) {
    val open = lyrics.songCommentsPanelOpen
    val listState = rememberLazyListState()
    val mediaId by bridge.playback.state.collectDerived { it.currentMediaId }
    val commentFontSize by bridge.settings.state.collectDerived {
        it.int(COMMENT_FONT_SIZE_KEY, DEFAULT_COMMENT_FONT_SIZE)
            .coerceIn(MIN_COMMENT_FONT_SIZE, MAX_COMMENT_FONT_SIZE)
    }
    val expandedTexts = remember(mediaId, lyrics.songCommentsSort) { mutableStateMapOf<String, Boolean>() }
    val overflowingTexts = remember(mediaId, lyrics.songCommentsSort, commentFontSize) { mutableStateMapOf<String, Boolean>() }
    val expandedReplies = remember(mediaId, lyrics.songCommentsSort) { mutableStateMapOf<String, Boolean>() }
    var previewImages by remember { mutableStateOf<List<String>>(emptyList()) }
    var previewIndex by remember { mutableIntStateOf(0) }
    var fontBarOpen by remember { mutableStateOf(false) }
    var draftText by remember(mediaId) { mutableStateOf("") }
    var replyTarget by remember(mediaId) { mutableStateOf<CommentReplyTarget?>(null) }
    var pendingPostRootId by remember(mediaId) { mutableStateOf("") }
    var lastHandledPostSeq by remember { mutableIntStateOf(lyrics.songCommentPostSeq) }
    val inputFocusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    LaunchedEffect(open, mediaId, lyrics.songCommentsSort) {
        if (open) listState.scrollToItem(0)
        if (!open) {
            previewImages = emptyList()
            fontBarOpen = false
            replyTarget = null
        }
    }
    LaunchedEffect(mediaId) {
        previewImages = emptyList()
    }
    LaunchedEffect(lyrics.songCommentPostSeq) {
        val seq = lyrics.songCommentPostSeq
        if (seq != lastHandledPostSeq) {
            lastHandledPostSeq = seq
            val postedRootId = pendingPostRootId.ifEmpty { replyTarget?.rootCommentId.orEmpty() }
            pendingPostRootId = ""
            draftText = ""
            replyTarget = null
            keyboardController?.hide()
            if (postedRootId.isNotEmpty()) {
                expandedReplies[postedRootId] = true
                if (lyrics.songCommentRepliesSupported && lyrics.songCommentReplies[postedRootId] == null) {
                    val root = lyrics.songComments.firstOrNull { it.id == postedRootId }
                    if (root != null && root.replyCount > root.replies.size) {
                        bridge.lyrics.loadSongCommentReplies(postedRootId, append = false)
                    }
                }
            }
        }
    }

    ShellBackHandler(BackPriority.Overlay, enabled = previewImages.isNotEmpty()) {
        previewImages = emptyList()
    }
    ShellBackHandler(
        BackPriority.Overlay,
        enabled = open && replyTarget != null && !lyrics.songCommentSubmitting && previewImages.isEmpty(),
    ) {
        replyTarget = null
    }

    Box(modifier.fillMaxSize()) {
        PlaybackDockedSheet(
            open = open,
            title = bridge.text("lyric.comments.title"),
            subtitle = if (lyrics.songCommentsTotal >= 0L) bridge.text("lyric.comments.count", lyrics.songCommentsTotal) else "",
            topPad = topPad,
            onDismiss = onDismiss,
            modifier = Modifier.fillMaxSize(),
            bottomInset = bottomInset,
            backdrop = backdrop,
            anchorX = anchorX,
            headerActions = {
                PlaybackPanelChip(
                    label = "Aa",
                    selected = fontBarOpen,
                    compact = true,
                    onClick = { fontBarOpen = !fontBarOpen },
                )
                if (lyrics.songCommentsSupportsLatest) {
                    PlaybackPanelChip(
                        label = bridge.text("lyric.comments.hot"),
                        selected = lyrics.songCommentsSort != "latest",
                        compact = true,
                        onClick = { bridge.lyrics.setSongCommentsSort("hot") },
                    )
                    PlaybackPanelChip(
                        label = bridge.text("lyric.comments.latest"),
                        selected = lyrics.songCommentsSort == "latest",
                        compact = true,
                        onClick = { bridge.lyrics.setSongCommentsSort("latest") },
                    )
                }
            },
        ) { _, _ ->
            AnimatedVisibility(
                visible = fontBarOpen,
                enter = expandVertically(Ui.springSpatial()) + fadeIn(Ui.springSnappy()),
                exit = shrinkVertically(Ui.springSnappy()) + fadeOut(Ui.springSnappy()),
            ) {
                CommentFontSizeBar(
                    bridge = bridge,
                    fontSize = commentFontSize,
                    onFontSizeChange = { next ->
                        bridge.settings.setValue(
                            COMMENT_FONT_SIZE_KEY,
                            next.coerceIn(MIN_COMMENT_FONT_SIZE, MAX_COMMENT_FONT_SIZE),
                        )
                    },
                )
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                lyrics.songCommentsLoading && lyrics.songComments.isEmpty() -> {
                    Column(
                        Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        LoadingIndicator()
                        Spacer(Modifier.height(10.dp))
                        BasicText(
                            text = bridge.text("lyric.comments.loading"),
                            style = uiText(Ui.textCallout, color = Ui.colors.textSecondary),
                        )
                    }
                }
                lyrics.songCommentsError.isNotEmpty() && lyrics.songComments.isEmpty() -> {
                    Column(
                        Modifier.align(Alignment.Center).padding(horizontal = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        BasicText(
                            text = lyrics.songCommentsError,
                            style = uiText(Ui.textCallout, color = Ui.colors.textSecondary)
                                .copy(textAlign = TextAlign.Center),
                        )
                        Spacer(Modifier.height(12.dp))
                        MiuixButton(
                            text = bridge.text("lyric.comments.retry"),
                            onClick = bridge.lyrics::reloadSongComments,
                            type = ButtonType.FilledTonal,
                            cornerRadius = Ui.radiusFull,
                        )
                    }
                }
                lyrics.songComments.isEmpty() && !lyrics.songCommentsHasMore -> {
                    EmptyState(
                        icon = "chat_bubble_outline",
                        title = bridge.text("lyric.comments.empty"),
                        message = "",
                        modifier = Modifier.fillMaxSize().padding(24.dp),
                    )
                }
                else -> {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = 12.dp,
                            bottom = if (lyrics.songCommentPostSupported) 12.dp else bottomInset + 20.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        itemsIndexed(
                            lyrics.songComments,
                            key = { idx, item -> "${idx}_${item.id}" },
                        ) { idx, item ->
                            val commentKey = item.id.ifEmpty { "idx_$idx" }
                            SongCommentCard(
                                bridge = bridge,
                                mediaId = mediaId,
                                item = item,
                                commentKey = commentKey,
                                repliesSupported = lyrics.songCommentRepliesSupported,
                                likeSupported = lyrics.songCommentLikeSupported,
                                postSupported = lyrics.songCommentPostSupported,
                                submitting = lyrics.songCommentSubmitting,
                                repliesState = if (item.id.isNotEmpty()) lyrics.songCommentReplies[item.id] else null,
                                expandedMap = expandedTexts,
                                overflowingMap = overflowingTexts,
                                repliesExpandedMap = expandedReplies,
                                commentFontSize = commentFontSize,
                                onImageClick = { imgs, index ->
                                    previewImages = imgs
                                    previewIndex = index.coerceIn(0, (imgs.size - 1).coerceAtLeast(0))
                                },
                                onLikeClick = { targetCommentId, nextLiked, rootId ->
                                    bridge.lyrics.toggleSongCommentLike(targetCommentId, nextLiked, rootId)
                                },
                                onReplyClick = { target ->
                                    replyTarget = target
                                    inputFocusRequester.requestFocus()
                                    keyboardController?.show()
                                },
                            )
                        }
                        if (lyrics.songCommentsHasMore || lyrics.songCommentsLoadingMore) {
                            item(key = "load_more") {
                                Box(
                                    Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    MiuixButton(
                                        text = bridge.text(
                                            when {
                                                lyrics.songCommentsLoadingMore -> "lyric.comments.loading"
                                                lyrics.songCommentsError.isNotEmpty() -> "lyric.comments.retry"
                                                else -> "lyric.comments.loadMore"
                                            },
                                        ),
                                        onClick = bridge.lyrics::loadMoreSongComments,
                                        enabled = !lyrics.songCommentsLoadingMore,
                                        type = ButtonType.FilledTonal,
                                        cornerRadius = Ui.radiusFull,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
            if (lyrics.songCommentPostSupported) {
                CommentComposerBar(
                    bridge = bridge,
                    text = draftText,
                    onTextChange = { draftText = it },
                    replyTarget = replyTarget,
                    onClearReplyTarget = { replyTarget = null },
                    submitting = lyrics.songCommentSubmitting,
                    bottomInset = bottomInset,
                    focusRequester = inputFocusRequester,
                    onSubmit = {
                        val trimmed = draftText.trim()
                        if (trimmed.isNotEmpty() && !lyrics.songCommentSubmitting) {
                            val target = replyTarget
                            pendingPostRootId = target?.rootCommentId.orEmpty()
                            bridge.lyrics.postSongComment(
                                content = trimmed,
                                replyToCommentId = target?.commentId.orEmpty(),
                                rootCommentId = target?.rootCommentId.orEmpty(),
                                replyToAuthor = target?.author.orEmpty(),
                            )
                        }
                    },
                )
            }
        }

        CommentImageLightboxHost(
            bridge = bridge,
            mediaId = mediaId,
            images = previewImages,
            index = previewIndex,
            topPad = topPad,
            bottomInset = bottomInset,
            onIndexChange = { previewIndex = it },
            onDismiss = { previewImages = emptyList() },
        )
    }
}

private const val COMMENT_FONT_SIZE_KEY = "commentFontSize"
private const val DEFAULT_COMMENT_FONT_SIZE = 14
private const val MIN_COMMENT_FONT_SIZE = 11
private const val MAX_COMMENT_FONT_SIZE = 22
private const val COLLAPSED_COMMENT_LINES = 4
private const val COLLAPSED_QUOTE_LINES = 3
private const val COLLAPSED_REPLY_LINES = 3
private const val QQ_EMOJI_URL_PREFIX = "https://y.qq.com/mediastyle/global/emoji/img/"

private val QuoteChainRegex = Regex("""//@([^:\n：]{1,32})([:：])""")
private val RichTokenRegex = Regex(
    """\[em](e\d+)\[/em]|https?://\S+|#([^#\n]{1,30})#|@([^\s@:：,，。!?！？()（）\[\]【】]{1,24})""",
    RegexOption.IGNORE_CASE,
)

private data class CommentRichContent(
    val text: AnnotatedString,
    val emojiCodes: Set<String>,
)

private fun buildCommentRichText(
    raw: String,
    baseColor: Color,
    quoteColor: Color,
    accentColor: Color,
): CommentRichContent {
    val emojiCodes = LinkedHashSet<String>()
    val annotated = buildAnnotatedString {
        fun appendSegment(segment: String, segmentColor: Color) {
            if (segment.isEmpty()) return
            var cursor = 0
            for (match in RichTokenRegex.findAll(segment)) {
                val start = match.range.first
                if (start > cursor) {
                    withStyle(SpanStyle(color = segmentColor)) {
                        append(segment.substring(cursor, start))
                    }
                }
                val emojiCode = match.groups[1]?.value?.lowercase()
                val hashtag = match.groups[2]?.value
                val mention = match.groups[3]?.value
                when {
                    emojiCode != null -> {
                        emojiCodes += emojiCode
                        appendInlineContent(id = "em:$emojiCode", alternateText = " ")
                    }
                    hashtag != null -> {
                        withStyle(SpanStyle(color = accentColor)) {
                            append(match.value)
                        }
                    }
                    mention != null -> {
                        val prev = if (start > 0) segment[start - 1] else null
                        val isEmailOrWord = prev != null &&
                            (prev.isLetterOrDigit() || prev == '_' || prev == '.' || prev == '@')
                        if (isEmailOrWord) {
                            withStyle(SpanStyle(color = segmentColor)) {
                                append(match.value)
                            }
                        } else {
                            withStyle(SpanStyle(color = accentColor)) {
                                append(match.value)
                            }
                        }
                    }
                    else -> {
                        withStyle(SpanStyle(color = segmentColor)) {
                            append(match.value)
                        }
                    }
                }
                cursor = match.range.last + 1
            }
            if (cursor < segment.length) {
                withStyle(SpanStyle(color = segmentColor)) {
                    append(segment.substring(cursor))
                }
            }
        }

        val quoteMatches = QuoteChainRegex.findAll(raw).toList()
        if (quoteMatches.isEmpty()) {
            appendSegment(raw, baseColor)
        } else {
            var pos = 0
            for ((idx, qm) in quoteMatches.withIndex()) {
                val segColor = if (idx == 0) baseColor else quoteColor
                if (qm.range.first > pos) {
                    appendSegment(raw.substring(pos, qm.range.first), segColor)
                }
                withStyle(SpanStyle(color = accentColor, fontWeight = FontWeight.SemiBold)) {
                    append(qm.value)
                }
                pos = qm.range.last + 1
            }
            if (pos < raw.length) {
                appendSegment(raw.substring(pos), quoteColor)
            }
        }
    }
    return CommentRichContent(annotated, emojiCodes)
}

@Composable
private fun CommentRichText(
    raw: String,
    fontSizeSp: Float,
    baseColor: Color,
    quoteColor: Color = Ui.colors.textSecondary,
    accentColor: Color = Ui.colors.accent,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    onTextLayout: ((TextLayoutResult) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val rich = remember(raw, baseColor, quoteColor, accentColor) {
        buildCommentRichText(raw, baseColor, quoteColor, accentColor)
    }
    val emojiSize = (fontSizeSp * 1.25f).sp
    val inlineContent = remember(rich.emojiCodes, fontSizeSp) {
        if (rich.emojiCodes.isEmpty()) {
            emptyMap()
        } else {
            rich.emojiCodes.associate { code ->
                "em:$code" to InlineTextContent(
                    placeholder = Placeholder(
                        width = emojiSize,
                        height = emojiSize,
                        placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter,
                    ),
                ) {
                    AsyncImage(
                        model = "$QQ_EMOJI_URL_PREFIX$code.png",
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                    )
                }
            }
        }
    }
    val style = uiText(fontSizeSp.sp, color = baseColor).copy(lineHeight = (fontSizeSp * 1.45f).sp)
    ComposeBasicText(
        text = rich.text,
        modifier = modifier,
        style = style,
        onTextLayout = onTextLayout,
        overflow = overflow,
        maxLines = maxLines,
        inlineContent = inlineContent,
    )
}

@Composable
private fun CommentFontSizeBar(
    bridge: PlayerBridge,
    fontSize: Int,
    onFontSizeChange: (Int) -> Unit,
) {
    val barShape = RoundedCornerShape(14.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .background(Ui.colors.surfaceRaised, barShape)
            .border(0.5.dp, Ui.colors.hairline, barShape)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        BasicText(
            text = bridge.text("lyric.comments.fontSize"),
            style = uiText(Ui.textCaption, bold = true, color = Ui.colors.textSecondary),
            maxLines = 1,
        )
        Spacer(Modifier.weight(1f))
        GlyphIconButton(
            icon = "remove",
            onClick = { onFontSizeChange(fontSize - 1) },
            enabled = fontSize > MIN_COMMENT_FONT_SIZE,
            width = 30.dp,
            height = 30.dp,
            iconSize = 16.dp,
            containerColor = Ui.colors.surfaceSunken,
            contentColor = Ui.colors.textPrimary,
        )
        Box(
            modifier = Modifier.width(42.dp),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                text = "${fontSize}sp",
                style = uiText(Ui.textCaption, bold = true, color = Ui.colors.textPrimary),
                maxLines = 1,
            )
        }
        GlyphIconButton(
            icon = "add",
            onClick = { onFontSizeChange(fontSize + 1) },
            enabled = fontSize < MAX_COMMENT_FONT_SIZE,
            width = 30.dp,
            height = 30.dp,
            iconSize = 16.dp,
            containerColor = Ui.colors.surfaceSunken,
            contentColor = Ui.colors.textPrimary,
        )
        PlaybackPanelChip(
            label = bridge.text("lyric.comments.fontReset"),
            selected = false,
            enabled = fontSize != DEFAULT_COMMENT_FONT_SIZE,
            compact = true,
            onClick = { onFontSizeChange(DEFAULT_COMMENT_FONT_SIZE) },
        )
    }
}

@Composable
private fun SongCommentCard(
    bridge: PlayerBridge,
    mediaId: String,
    item: SongCommentItem,
    commentKey: String,
    repliesSupported: Boolean,
    likeSupported: Boolean,
    postSupported: Boolean,
    submitting: Boolean,
    repliesState: SongCommentRepliesState?,
    expandedMap: MutableMap<String, Boolean>,
    overflowingMap: MutableMap<String, Boolean>,
    repliesExpandedMap: MutableMap<String, Boolean>,
    commentFontSize: Int,
    onImageClick: (List<String>, Int) -> Unit,
    onLikeClick: (String, Boolean, String) -> Unit,
    onReplyClick: (CommentReplyTarget) -> Unit,
) {
    val scale = commentFontSize / DEFAULT_COMMENT_FONT_SIZE.toFloat()
    val bodySp = commentFontSize.toFloat()
    val authorSp = (Ui.textCallout.value * scale).coerceIn(11f, 21f)
    val captionSp = (Ui.textCaption.value * scale).coerceIn(10.5f, 20f)
    val microSp = (Ui.textMicro.value * scale).coerceIn(9.5f, 17f)

    val cardColor = Ui.colors.surfaceRaised
    val quoteColor = Ui.colors.surfaceSunken
    val cardShape = RoundedCornerShape(18.dp)
    val displayReplies = if (repliesState != null && repliesState.items.isNotEmpty()) repliesState.items else item.replies
    val replyTotal = maxOf(item.replyCount, repliesState?.totalCount ?: 0L, displayReplies.size.toLong())
    val hasRepliesEntry = item.replies.isNotEmpty() || item.replyCount > 0L || repliesState != null
    val repliesOpen = repliesExpandedMap[commentKey] == true

    Column(
        Modifier
            .fillMaxWidth()
            .background(cardColor, cardShape)
            .padding(14.dp)
            .animateContentSize(),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            ProviderBoundAvatar(
                bridge = bridge,
                mediaId = mediaId,
                avatarUrl = item.avatarUrl,
                size = 34.dp,
                iconSize = 18.dp,
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                BasicText(
                    text = item.author,
                    style = uiText(authorSp.sp, bold = true, color = Ui.colors.textPrimary),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = commentMetaText(item)
                if (meta.isNotEmpty()) {
                    Spacer(Modifier.height(1.dp))
                    BasicText(
                        text = meta,
                        style = uiText(microSp.sp, color = Ui.colors.textSecondary),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            CommentLikesBadge(
                likeCount = item.likeCount,
                liked = item.liked,
                iconSize = 15.dp,
                textSp = microSp,
                enabled = likeSupported && item.id.isNotEmpty(),
                onClick = { onLikeClick(item.id, !item.liked, "") },
            )
        }
        Spacer(Modifier.height(8.dp))
        CollapsibleCommentText(
            bridge = bridge,
            text = item.content,
            textKey = "body:$commentKey",
            collapsedMaxLines = COLLAPSED_COMMENT_LINES,
            fontSizeSp = bodySp,
            baseColor = Ui.colors.textPrimary,
            toggleSp = captionSp,
            expandedMap = expandedMap,
            overflowingMap = overflowingMap,
        )
        if (item.images.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            CommentImageGrid(
                bridge = bridge,
                mediaId = mediaId,
                images = item.images,
                onImageClick = onImageClick,
            )
        }
        if (item.replyToContent.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            val quoteShape = RoundedCornerShape(12.dp)
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(quoteColor, quoteShape)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            ) {
                if (item.replyToAuthor.isNotEmpty()) {
                    BasicText(
                        text = bridge.text("lyric.comments.replyPrefix") + item.replyToAuthor,
                        style = uiText(captionSp.sp, bold = true, color = Ui.colors.textSecondary),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                }
                CollapsibleCommentText(
                    bridge = bridge,
                    text = item.replyToContent,
                    textKey = "quote:$commentKey",
                    collapsedMaxLines = COLLAPSED_QUOTE_LINES,
                    fontSizeSp = captionSp,
                    baseColor = Ui.colors.textSecondary,
                    toggleSp = captionSp,
                    expandedMap = expandedMap,
                    overflowingMap = overflowingMap,
                )
            }
        }
        val canReplyRoot = postSupported && item.id.isNotEmpty()
        if (hasRepliesEntry || canReplyRoot) {
            Spacer(Modifier.height(8.dp))
            val chipShape = RoundedCornerShape(Ui.radiusFull)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (hasRepliesEntry) {
                    Row(
                        modifier = Modifier
                            .clip(chipShape)
                            .background(quoteColor, chipShape)
                            .clickable {
                                val nextOpen = !repliesOpen
                                repliesExpandedMap[commentKey] = nextOpen
                                val needsRemoteLoad = item.replies.isEmpty() ||
                                    item.replies.size < item.replyCount ||
                                    item.replies.any { it.avatarUrl.isEmpty() }
                                if (nextOpen && repliesSupported && item.id.isNotEmpty() && repliesState == null && needsRemoteLoad) {
                                    bridge.lyrics.loadSongCommentReplies(item.id, append = false)
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BasicText(
                            text = if (repliesOpen) {
                                bridge.text("lyric.comments.hideReplies")
                            } else {
                                bridge.text("lyric.comments.viewReplies", replyTotal)
                            },
                            style = uiText(captionSp.sp, bold = true, color = Ui.colors.accent),
                            maxLines = 1,
                        )
                        Spacer(Modifier.width(2.dp))
                        Glyph(
                            name = "expand_more",
                            modifier = Modifier.rotate(if (repliesOpen) 180f else 0f),
                            size = 15.dp,
                            color = Ui.colors.accent,
                        )
                    }
                }
                if (canReplyRoot) {
                    Row(
                        modifier = Modifier
                            .clip(chipShape)
                            .background(quoteColor, chipShape)
                            .clickable(enabled = !submitting) {
                                onReplyClick(
                                    CommentReplyTarget(
                                        commentId = item.id,
                                        rootCommentId = item.id,
                                        author = item.author,
                                    ),
                                )
                            }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Glyph(
                            name = "reply",
                            size = 14.dp,
                            color = Ui.colors.textSecondary,
                        )
                        BasicText(
                            text = bridge.text("lyric.comments.replyAction"),
                            style = uiText(captionSp.sp, color = Ui.colors.textSecondary),
                            maxLines = 1,
                        )
                    }
                }
            }
            if (hasRepliesEntry && repliesOpen) {
                Spacer(Modifier.height(8.dp))
                val repliesShape = RoundedCornerShape(12.dp)
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 6.dp)
                        .background(quoteColor, repliesShape)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    displayReplies.forEachIndexed { rIdx, reply ->
                        val replyKey = "reply:$commentKey:${reply.id.ifEmpty { rIdx.toString() }}"
                        key(replyKey) {
                            if (rIdx > 0) {
                                Box(Modifier.fillMaxWidth().height(0.5.dp).background(Ui.colors.hairline))
                            }
                            SongCommentReplyRow(
                                bridge = bridge,
                                mediaId = mediaId,
                                reply = reply,
                                replyKey = replyKey,
                                rootCommentId = item.id,
                                likeSupported = likeSupported,
                                postSupported = postSupported,
                                submitting = submitting,
                                expandedMap = expandedMap,
                                overflowingMap = overflowingMap,
                                captionSp = captionSp,
                                microSp = microSp,
                                onImageClick = onImageClick,
                                onLikeClick = onLikeClick,
                                onReplyClick = onReplyClick,
                            )
                        }
                    }
                    when {
                        repliesState?.loading == true -> {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                LoadingIndicator()
                                BasicText(
                                    text = bridge.text("lyric.comments.loading"),
                                    style = uiText(captionSp.sp, color = Ui.colors.textSecondary),
                                    maxLines = 1,
                                )
                            }
                        }
                        repliesState?.error?.isNotEmpty() == true -> {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                BasicText(
                                    text = repliesState.error.ifBlank { bridge.text("lyric.comments.repliesFailed") },
                                    modifier = Modifier.weight(1f),
                                    style = uiText(captionSp.sp, color = Ui.colors.textSecondary),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (item.id.isNotEmpty()) {
                                    BasicText(
                                        text = bridge.text("lyric.comments.retry"),
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable {
                                                bridge.lyrics.loadSongCommentReplies(
                                                    item.id,
                                                    append = repliesState.hasMore,
                                                )
                                            }
                                            .padding(horizontal = 6.dp, vertical = 2.dp),
                                        style = uiText(captionSp.sp, bold = true, color = Ui.colors.accent),
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                        displayReplies.isEmpty() -> {
                            BasicText(
                                text = bridge.text("lyric.comments.noReplies"),
                                style = uiText(captionSp.sp, color = Ui.colors.textSecondary),
                                maxLines = 1,
                            )
                        }
                        repliesState?.hasMore == true && item.id.isNotEmpty() -> {
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable {
                                        bridge.lyrics.loadSongCommentReplies(item.id, append = true)
                                    }
                                    .padding(horizontal = 4.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                BasicText(
                                    text = bridge.text("lyric.comments.loadMoreReplies"),
                                    style = uiText(captionSp.sp, bold = true, color = Ui.colors.accent),
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SongCommentReplyRow(
    bridge: PlayerBridge,
    mediaId: String,
    reply: SongCommentItem,
    replyKey: String,
    rootCommentId: String,
    likeSupported: Boolean,
    postSupported: Boolean,
    submitting: Boolean,
    expandedMap: MutableMap<String, Boolean>,
    overflowingMap: MutableMap<String, Boolean>,
    captionSp: Float,
    microSp: Float,
    onImageClick: (List<String>, Int) -> Unit,
    onLikeClick: (String, Boolean, String) -> Unit,
    onReplyClick: (CommentReplyTarget) -> Unit,
) {
    val textPrimary = Ui.colors.textPrimary
    val textSecondary = Ui.colors.textSecondary
    val accentColor = Ui.colors.accent
    val replyPrefix = bridge.text("lyric.comments.replyPrefix")
    val authorAnnotated = remember(reply.author, reply.replyToAuthor, replyPrefix, textPrimary, textSecondary, accentColor) {
        buildAnnotatedString {
            withStyle(SpanStyle(color = textPrimary, fontWeight = FontWeight.Bold)) {
                append(reply.author)
            }
            if (reply.replyToAuthor.isNotEmpty()) {
                val hasAt = replyPrefix.endsWith("@")
                val verb = if (hasAt) replyPrefix.dropLast(1) else replyPrefix
                val target = (if (hasAt) "@" else "") + reply.replyToAuthor
                withStyle(SpanStyle(color = textSecondary)) {
                    append(" ")
                    append(verb)
                }
                withStyle(SpanStyle(color = accentColor, fontWeight = FontWeight.SemiBold)) {
                    append(target)
                }
            }
        }
    }

    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            ProviderBoundAvatar(
                bridge = bridge,
                mediaId = mediaId,
                avatarUrl = reply.avatarUrl,
                size = 24.dp,
                iconSize = 14.dp,
            )
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                ComposeBasicText(
                    text = authorAnnotated,
                    style = uiText(captionSp.sp, color = textPrimary).copy(lineHeight = (captionSp * 1.35f).sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = commentMetaText(reply)
                if (meta.isNotEmpty()) {
                    BasicText(
                        text = meta,
                        style = uiText(microSp.sp, color = textSecondary),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (postSupported && reply.id.isNotEmpty() && rootCommentId.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(Ui.radiusFull))
                            .clickable(enabled = !submitting) {
                                onReplyClick(
                                    CommentReplyTarget(
                                        commentId = reply.id,
                                        rootCommentId = rootCommentId,
                                        author = reply.author,
                                    ),
                                )
                            }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Glyph(
                            name = "reply",
                            size = 13.dp,
                            color = textSecondary,
                        )
                    }
                }
                CommentLikesBadge(
                    likeCount = reply.likeCount,
                    liked = reply.liked,
                    iconSize = 13.dp,
                    textSp = microSp,
                    enabled = likeSupported && reply.id.isNotEmpty(),
                    onClick = { onLikeClick(reply.id, !reply.liked, rootCommentId) },
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        CollapsibleCommentText(
            bridge = bridge,
            text = reply.content,
            textKey = replyKey,
            collapsedMaxLines = COLLAPSED_REPLY_LINES,
            fontSizeSp = captionSp,
            baseColor = textPrimary,
            toggleSp = captionSp,
            expandedMap = expandedMap,
            overflowingMap = overflowingMap,
        )
        if (reply.replyToContent.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            val snippetShape = RoundedCornerShape(8.dp)
            val snippetText = if (reply.replyToAuthor.isNotEmpty()) {
                "${reply.replyToAuthor}: ${reply.replyToContent}"
            } else {
                reply.replyToContent
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Ui.colors.surfaceRaised, snippetShape)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            ) {
                CommentRichText(
                    raw = snippetText,
                    fontSizeSp = microSp,
                    baseColor = textSecondary,
                    quoteColor = textSecondary,
                    accentColor = accentColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (reply.images.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            CommentImageGrid(
                bridge = bridge,
                mediaId = mediaId,
                images = reply.images,
                onImageClick = onImageClick,
            )
        }
    }
}

/**
 * Resolves a reply avatar strictly through the owning song provider's host resource boundary
 * so Coil only reads local cached files rather than issuing unrestricted network requests.
 */
@Composable
private fun ProviderBoundAvatar(
    bridge: PlayerBridge,
    mediaId: String,
    avatarUrl: String,
    size: Dp,
    iconSize: Dp,
) {
    val resolvedPath by produceState(initialValue = "", bridge, mediaId, avatarUrl) {
        value = if (mediaId.isNotEmpty() && avatarUrl.isNotEmpty()) {
            bridge.lyrics.resolveCommentAvatar(mediaId, avatarUrl)
        } else {
            ""
        }
    }
    CoverImage(
        source = resolvedPath.ifEmpty { null },
        modifier = Modifier.size(size),
        radius = size / 2,
        icon = "person",
        iconSize = iconSize,
        crop = true,
    )
}

@Composable
private fun ProviderBoundCommentImage(
    bridge: PlayerBridge,
    mediaId: String,
    imageUrl: String,
    modifier: Modifier = Modifier,
    radius: Dp,
    iconSize: Dp,
) {
    val resolvedPath by produceState(initialValue = "", bridge, mediaId, imageUrl) {
        value = if (mediaId.isNotEmpty() && imageUrl.isNotEmpty()) {
            bridge.lyrics.resolveCommentImage(mediaId, imageUrl)
        } else {
            ""
        }
    }
    CoverImage(
        source = resolvedPath.ifEmpty { null },
        modifier = modifier,
        radius = radius,
        icon = "image",
        iconSize = iconSize,
        crop = true,
        fadeIn = true,
    )
}

@Composable
private fun CommentImageGrid(
    bridge: PlayerBridge,
    mediaId: String,
    images: List<String>,
    onImageClick: (List<String>, Int) -> Unit,
) {
    val capped = remember(images) { images.take(9) }
    if (capped.isEmpty()) return
    if (capped.size == 1) {
        val shape = RoundedCornerShape(10.dp)
        Box(
            modifier = Modifier
                .width(180.dp)
                .height(148.dp)
                .clip(shape)
                .border(0.5.dp, Ui.colors.hairline, shape)
                .clickable { onImageClick(capped, 0) },
        ) {
            ProviderBoundCommentImage(
                bridge = bridge,
                mediaId = mediaId,
                imageUrl = capped[0],
                modifier = Modifier.fillMaxSize(),
                radius = 10.dp,
                iconSize = 24.dp,
            )
        }
    } else {
        val rows = remember(capped) { capped.chunked(3) }
        val cellShape = RoundedCornerShape(8.dp)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            rows.forEachIndexed { rowIdx, row ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    row.forEachIndexed { colIdx, url ->
                        val imageIdx = rowIdx * 3 + colIdx
                        Box(
                            modifier = Modifier
                                .size(80.dp)
                                .clip(cellShape)
                                .border(0.5.dp, Ui.colors.hairline, cellShape)
                                .clickable { onImageClick(capped, imageIdx) },
                        ) {
                            ProviderBoundCommentImage(
                                bridge = bridge,
                                mediaId = mediaId,
                                imageUrl = url,
                                modifier = Modifier.fillMaxSize(),
                                radius = 8.dp,
                                iconSize = 20.dp,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CommentImageLightboxHost(
    bridge: PlayerBridge,
    mediaId: String,
    images: List<String>,
    index: Int,
    topPad: Dp,
    bottomInset: Dp,
    onIndexChange: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var activeImages by remember { mutableStateOf<List<String>>(emptyList()) }
    var activeIndex by remember { mutableIntStateOf(0) }
    val open = images.isNotEmpty()
    if (open) {
        activeImages = images
        activeIndex = index
    }
    val kState = animateFloatAsState(
        targetValue = if (open) 1f else 0f,
        animationSpec = if (open) {
            Ui.springSpatial(visibilityThreshold = 0.001f)
        } else {
            Ui.springSnappy(visibilityThreshold = 0.001f)
        },
        label = "commentLightboxZoom",
    )
    val visible by remember(kState) { derivedStateOf { kState.value > 0.005f } }
    LaunchedEffect(open, visible) {
        if (!open && !visible) activeImages = emptyList()
    }
    if (activeImages.isEmpty() || (!open && !visible)) return

    CommentImageLightbox(
        bridge = bridge,
        mediaId = mediaId,
        images = activeImages,
        index = activeIndex,
        progress = { kState.value },
        topPad = topPad,
        bottomInset = bottomInset,
        onIndexChange = onIndexChange,
        onDismiss = onDismiss,
    )
}

private const val LightboxMinScale = 1f
private const val LightboxMaxScale = 5f
private const val LightboxDoubleTapScale = 2.5f
private const val LightboxZoomStep = 0.5f

/**
 * Clamp pan [offset] against the actual [ContentScale.Fit] rendered image bounds inside
 * [containerSize], rather than the container itself, so narrow or short images cannot be
 * dragged out of the viewport.
 */
internal fun clampLightboxOffset(
    offset: Offset,
    scale: Float,
    containerSize: IntSize,
    intrinsicSize: Size,
): Offset {
    if (scale <= LightboxMinScale + 0.001f || containerSize.width <= 0 || containerSize.height <= 0) {
        return Offset.Zero
    }
    if (!intrinsicSize.isSpecified || intrinsicSize.width <= 0f || intrinsicSize.height <= 0f) {
        return Offset.Zero
    }
    val cw = containerSize.width.toFloat()
    val ch = containerSize.height.toFloat()
    val fit = minOf(cw / intrinsicSize.width, ch / intrinsicSize.height)
    val fittedW = intrinsicSize.width * fit
    val fittedH = intrinsicSize.height * fit
    val maxX = ((fittedW * scale - cw) / 2f).coerceAtLeast(0f)
    val maxY = ((fittedH * scale - ch) / 2f).coerceAtLeast(0f)
    return Offset(
        x = offset.x.coerceIn(-maxX, maxX),
        y = offset.y.coerceIn(-maxY, maxY),
    )
}

/** Target (scale, offset) when double-tapping [tapOffset] in [containerSize]. */
internal fun computeLightboxDoubleTapTarget(
    currentScale: Float,
    tapOffset: Offset,
    containerSize: IntSize,
    intrinsicSize: Size,
): Pair<Float, Offset> {
    if (currentScale > LightboxMinScale + 0.01f) {
        return LightboxMinScale to Offset.Zero
    }
    val center = Offset(containerSize.width / 2f, containerSize.height / 2f)
    val rawOffset = (center - tapOffset) * (LightboxDoubleTapScale - LightboxMinScale)
    val clamped = clampLightboxOffset(rawOffset, LightboxDoubleTapScale, containerSize, intrinsicSize)
    return LightboxDoubleTapScale to clamped
}

private fun resolvedIntrinsicSize(state: AsyncImagePainter.State): Size {
    val success = state as? AsyncImagePainter.State.Success ?: return Size.Unspecified
    val painterSize = success.painter.intrinsicSize
    if (painterSize.isSpecified && painterSize.width > 0f && painterSize.height > 0f) {
        return painterSize
    }
    val w = success.result.image.width
    val h = success.result.image.height
    return if (w > 0 && h > 0) Size(w.toFloat(), h.toFloat()) else Size.Unspecified
}

@Composable
private fun CommentImageLightbox(
    bridge: PlayerBridge,
    mediaId: String,
    images: List<String>,
    index: Int,
    progress: () -> Float,
    topPad: Dp,
    bottomInset: Dp,
    onIndexChange: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val safeIndex = index.coerceIn(0, (images.size - 1).coerceAtLeast(0))
    val currentUrl = images.getOrNull(safeIndex).orEmpty()
    val resolvedPath by produceState<String?>(initialValue = null, bridge, mediaId, currentUrl) {
        value = if (mediaId.isNotEmpty() && currentUrl.isNotEmpty()) {
            bridge.lyrics.resolveCommentImage(mediaId, currentUrl)
        } else {
            ""
        }
    }
    var imageState by remember(currentUrl, resolvedPath) {
        mutableStateOf<AsyncImagePainter.State>(AsyncImagePainter.State.Empty)
    }
    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    val intrinsicSize = remember(imageState) { resolvedIntrinsicSize(imageState) }
    val imageLoaded = imageState is AsyncImagePainter.State.Success && intrinsicSize.isSpecified

    val scaleAnim = remember(currentUrl) { Animatable(LightboxMinScale) }
    val offsetXAnim = remember(currentUrl) { Animatable(0f) }
    val offsetYAnim = remember(currentUrl) { Animatable(0f) }
    var targetScale by remember(currentUrl) { mutableFloatStateOf(LightboxMinScale) }
    var targetOffset by remember(currentUrl) { mutableStateOf(Offset.Zero) }
    val scope = rememberCoroutineScope()
    var zoomAnimJob by remember(currentUrl) { mutableStateOf<Job?>(null) }
    val latestOnDismiss by rememberUpdatedState(onDismiss)

    fun animateZoomTo(nextTargetScale: Float, nextTargetOffset: Offset, durationMs: Int = Ui.motionBase) {
        val currentIntrinsic = resolvedIntrinsicSize(imageState)
        val clampedScale = nextTargetScale.coerceIn(LightboxMinScale, LightboxMaxScale)
        val clampedOffset = clampLightboxOffset(nextTargetOffset, clampedScale, containerSize, currentIntrinsic)
        targetScale = clampedScale
        targetOffset = clampedOffset
        zoomAnimJob?.cancel()
        zoomAnimJob = scope.launch {
            val spec = tween<Float>(durationMillis = durationMs, easing = Ui.easeEnter)
            launch { scaleAnim.animateTo(clampedScale, spec) }
            launch { offsetXAnim.animateTo(clampedOffset.x, spec) }
            launch { offsetYAnim.animateTo(clampedOffset.y, spec) }
        }
    }

    fun stepZoom(delta: Float) {
        if (!imageLoaded) return
        val curScale = targetScale
        val nextScale = (curScale + delta).coerceIn(LightboxMinScale, LightboxMaxScale)
        val ratio = if (curScale > 0f) nextScale / curScale else 1f
        val scaledOffset = if (nextScale <= LightboxMinScale + 0.001f) {
            Offset.Zero
        } else {
            Offset(targetOffset.x * ratio, targetOffset.y * ratio)
        }
        animateZoomTo(nextScale, scaledOffset, durationMs = Ui.motionFast)
    }

    // Re-clamp pan offset whenever the viewport or decoded image dimensions change.
    LaunchedEffect(containerSize, intrinsicSize) {
        val curOffset = Offset(offsetXAnim.value, offsetYAnim.value)
        val clamped = clampLightboxOffset(curOffset, scaleAnim.value, containerSize, intrinsicSize)
        targetOffset = clampLightboxOffset(targetOffset, targetScale, containerSize, intrinsicSize)
        if (clamped != curOffset) {
            offsetXAnim.snapTo(clamped.x)
            offsetYAnim.snapTo(clamped.y)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = 0.88f * progress().coerceIn(0f, 1f) }
                .background(Color.Black)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = { if (scaleAnim.value <= LightboxMinScale + 0.01f) latestOnDismiss() },
                ),
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds()
                .graphicsLayer {
                    val p = progress()
                    val alphaK = p.coerceIn(0f, 1f)
                    val contentScale = 0.90f + 0.10f * p.coerceIn(0f, 1.04f)
                    scaleX = contentScale
                    scaleY = contentScale
                    alpha = alphaK
                }
                .padding(
                    start = 16.dp,
                    end = 16.dp,
                    top = topPad + 56.dp,
                    bottom = bottomInset + 64.dp,
                )
                .clipToBounds()
                .onSizeChanged { containerSize = it }
                .pointerInput(currentUrl) {
                    detectTapGestures(
                        onTap = {
                            if (scaleAnim.value <= LightboxMinScale + 0.01f) latestOnDismiss()
                        },
                        onDoubleTap = { tapOffset ->
                            val sizeNow = resolvedIntrinsicSize(imageState)
                            if (imageState !is AsyncImagePainter.State.Success || !sizeNow.isSpecified) {
                                return@detectTapGestures
                            }
                            val (nextScale, nextOffset) = computeLightboxDoubleTapTarget(
                                currentScale = scaleAnim.value,
                                tapOffset = tapOffset,
                                containerSize = containerSize,
                                intrinsicSize = sizeNow,
                            )
                            animateZoomTo(nextScale, nextOffset, durationMs = Ui.motionBase)
                        },
                    )
                }
                .pointerInput(currentUrl) {
                    detectTransformGestures { centroid, pan, zoom, _ ->
                        val sizeNow = resolvedIntrinsicSize(imageState)
                        if (imageState !is AsyncImagePainter.State.Success || !sizeNow.isSpecified) {
                            return@detectTransformGestures
                        }
                        if (zoomAnimJob?.isActive == true) {
                            zoomAnimJob?.cancel()
                            zoomAnimJob = null
                            targetScale = scaleAnim.value
                            targetOffset = Offset(offsetXAnim.value, offsetYAnim.value)
                        }
                        val oldScale = targetScale
                        val nextScale = (oldScale * zoom).coerceIn(LightboxMinScale, LightboxMaxScale)
                        if (nextScale > LightboxMinScale + 0.001f || oldScale > LightboxMinScale + 0.001f) {
                            val center = Offset(containerSize.width / 2f, containerSize.height / 2f)
                            val ratio = if (oldScale > 0f) nextScale / oldScale else 1f
                            val focal = centroid - center
                            val rawOffset = if (nextScale <= LightboxMinScale + 0.001f) {
                                Offset.Zero
                            } else {
                                targetOffset * ratio + focal * (1f - ratio) + pan
                            }
                            val clamped = clampLightboxOffset(rawOffset, nextScale, containerSize, sizeNow)
                            targetScale = nextScale
                            targetOffset = clamped
                            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                scaleAnim.snapTo(nextScale)
                                offsetXAnim.snapTo(clamped.x)
                                offsetYAnim.snapTo(clamped.y)
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            val resolvedModel = resolvedPath
            if (!resolvedModel.isNullOrEmpty()) {
                val model = remember(resolvedModel) { coverModel(resolvedModel) }
                AsyncImage(
                    model = model,
                    contentDescription = null,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = scaleAnim.value
                            scaleY = scaleAnim.value
                            translationX = offsetXAnim.value
                            translationY = offsetYAnim.value
                        },
                    contentScale = ContentScale.Fit,
                    onState = { imageState = it },
                )
            }
            when {
                resolvedModel == null || imageState is AsyncImagePainter.State.Loading -> LoadingIndicator()
                resolvedModel.isEmpty() || imageState is AsyncImagePainter.State.Error -> Glyph(
                    name = "broken_image",
                    size = 36.dp,
                    color = Color.White.copy(alpha = 0.65f),
                )
                else -> Unit
            }
        }

        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(top = topPad + 12.dp, start = 16.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            if (images.size > 1) {
                val pillShape = RoundedCornerShape(Ui.radiusFull)
                Box(
                    modifier = Modifier
                        .background(Color.Black.copy(alpha = 0.50f), pillShape)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    BasicText(
                        text = "${safeIndex + 1} / ${images.size}",
                        style = uiText(Ui.textCaption, bold = true, color = Color.White),
                        maxLines = 1,
                    )
                }
            } else {
                Spacer(Modifier.width(1.dp))
            }
            GlyphIconButton(
                icon = "close",
                onClick = onDismiss,
                width = 36.dp,
                height = 36.dp,
                iconSize = 20.dp,
                containerColor = Color.White.copy(alpha = 0.14f),
                contentColor = Color.White,
            )
        }

        if (images.size > 1) {
            if (safeIndex > 0) {
                GlyphIconButton(
                    icon = "chevron_left",
                    onClick = { onIndexChange(safeIndex - 1) },
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = 12.dp),
                    width = 40.dp,
                    height = 40.dp,
                    iconSize = 24.dp,
                    containerColor = Color.Black.copy(alpha = 0.45f),
                    contentColor = Color.White,
                )
            }
            if (safeIndex < images.lastIndex) {
                GlyphIconButton(
                    icon = "chevron_right",
                    onClick = { onIndexChange(safeIndex + 1) },
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 12.dp),
                    width = 40.dp,
                    height = 40.dp,
                    iconSize = 24.dp,
                    containerColor = Color.Black.copy(alpha = 0.45f),
                    contentColor = Color.White,
                )
            }
        }

        val currentScale = scaleAnim.value
        val canZoomOut = imageLoaded && currentScale > LightboxMinScale + 0.01f
        val canZoomIn = imageLoaded && currentScale < LightboxMaxScale - 0.01f
        val zoomOutLabel = bridge.text("lyric.comments.zoomOut")
        val zoomInLabel = bridge.text("lyric.comments.zoomIn")
        val zoomResetLabel = bridge.text("lyric.comments.zoomReset")
        val zoomPercent = "${(currentScale * 100f).roundToInt()}%"
        val zoomPillShape = RoundedCornerShape(Ui.radiusFull)
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = bottomInset + 16.dp)
                .background(Color.Black.copy(alpha = 0.55f), zoomPillShape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            GlyphIconButton(
                icon = "remove",
                onClick = { stepZoom(-LightboxZoomStep) },
                modifier = Modifier.semantics { contentDescription = zoomOutLabel },
                enabled = canZoomOut,
                width = 32.dp,
                height = 32.dp,
                iconSize = 18.dp,
                containerColor = Color.Transparent,
                contentColor = if (canZoomOut) Color.White else Color.White.copy(alpha = 0.4f),
            )
            Box(
                modifier = Modifier
                    .clip(zoomPillShape)
                    .semantics(mergeDescendants = true) {
                        role = Role.Button
                        contentDescription = "$zoomResetLabel ($zoomPercent)"
                    }
                    .clickable(enabled = canZoomOut) {
                        animateZoomTo(LightboxMinScale, Offset.Zero, durationMs = Ui.motionFast)
                    }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    text = zoomPercent,
                    style = uiText(Ui.textCaption, bold = true, color = Color.White),
                    maxLines = 1,
                )
            }
            GlyphIconButton(
                icon = "add",
                onClick = { stepZoom(LightboxZoomStep) },
                modifier = Modifier.semantics { contentDescription = zoomInLabel },
                enabled = canZoomIn,
                width = 32.dp,
                height = 32.dp,
                iconSize = 18.dp,
                containerColor = Color.Transparent,
                contentColor = if (canZoomIn) Color.White else Color.White.copy(alpha = 0.4f),
            )
        }
    }
}

@Composable
private fun CollapsibleCommentText(
    bridge: PlayerBridge,
    text: String,
    textKey: String,
    collapsedMaxLines: Int,
    fontSizeSp: Float,
    baseColor: Color,
    toggleSp: Float,
    expandedMap: MutableMap<String, Boolean>,
    overflowingMap: MutableMap<String, Boolean>,
    modifier: Modifier = Modifier,
) {
    val expanded = expandedMap[textKey] == true
    val isOverflowing = overflowingMap[textKey] == true
    Column(modifier.fillMaxWidth().animateContentSize(animationSpec = Ui.springSpatial())) {
        CommentRichText(
            raw = text,
            fontSizeSp = fontSizeSp,
            baseColor = baseColor,
            maxLines = if (expanded) Int.MAX_VALUE else collapsedMaxLines,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { result ->
                if (!expanded && (result.hasVisualOverflow || result.lineCount > collapsedMaxLines)) {
                    overflowingMap[textKey] = true
                }
            },
        )
        if (isOverflowing || expanded) {
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { expandedMap[textKey] = !expanded }
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicText(
                    text = bridge.text(if (expanded) "common.collapse" else "common.expand"),
                    style = uiText(toggleSp.sp, bold = true, color = Ui.colors.accent),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun CommentComposerBar(
    bridge: PlayerBridge,
    text: String,
    onTextChange: (String) -> Unit,
    replyTarget: CommentReplyTarget?,
    onClearReplyTarget: () -> Unit,
    submitting: Boolean,
    bottomInset: Dp,
    focusRequester: FocusRequester,
    onSubmit: () -> Unit,
) {
    val canSend = text.trim().isNotEmpty() && !submitting
    val imeBottom = with(LocalDensity.current) { WindowInsets.ime.getBottom(this).toDp() }
    Column(
        modifier = Modifier.fillMaxWidth(),
    ) {
        PlaybackPanelDivider(Modifier.padding(bottom = 8.dp))
        AnimatedVisibility(
            visible = replyTarget != null,
            enter = expandVertically(Ui.springSpatial()) + fadeIn(Ui.springSnappy()),
            exit = shrinkVertically(Ui.springSnappy()) + fadeOut(Ui.springSnappy()),
        ) {
            val target = replyTarget
            if (target != null) {
                val bannerShape = RoundedCornerShape(14.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
                        .background(Ui.colors.surfaceSunken, bannerShape)
                        .padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Glyph(
                        name = "reply",
                        size = 16.dp,
                        color = Ui.colors.accent,
                    )
                    BasicText(
                        text = bridge.text("lyric.comments.replyingTo", target.author),
                        modifier = Modifier.weight(1f),
                        style = uiText(Ui.textCaption, bold = true, color = Ui.colors.accent),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    GlyphIconButton(
                        icon = "close",
                        onClick = onClearReplyTarget,
                        enabled = !submitting,
                        width = 34.dp,
                        height = 34.dp,
                        iconSize = 18.dp,
                        containerColor = Ui.colors.surfaceRaised,
                        contentColor = Ui.colors.textPrimary,
                    )
                }
            }
        }
        val inputShape = RoundedCornerShape(20.dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = maxOf(bottomInset, imeBottom) + 10.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 40.dp, max = 104.dp)
                    .background(Ui.colors.surfaceRaised, inputShape)
                    .border(0.5.dp, Ui.colors.hairline, inputShape)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (text.isEmpty()) {
                    BasicText(
                        text = bridge.text(
                            if (replyTarget != null) "lyric.comments.replyPlaceholder"
                            else "lyric.comments.inputPlaceholder",
                        ),
                        style = uiText(Ui.textCallout, color = Ui.colors.textTertiary),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = text,
                    onValueChange = { next ->
                        if (next.length <= 2000) onTextChange(next)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                        .onPreviewKeyEvent { event ->
                            if (event.type == KeyEventType.KeyDown
                                && (event.key == Key.Enter || event.key == Key.NumPadEnter)
                                && !event.isShiftPressed
                            ) {
                                if (canSend) onSubmit()
                                true
                            } else {
                                false
                            }
                        },
                    enabled = !submitting,
                    textStyle = uiText(Ui.textCallout, color = Ui.colors.textPrimary).copy(
                        fontFamily = LocalUiFontFamily.current,
                    ),
                    cursorBrush = SolidColor(Ui.colors.accent),
                    maxLines = 4,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { if (canSend) onSubmit() }),
                )
            }
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(if (canSend) Ui.colors.accent else Ui.colors.surfaceRaised)
                    .let { if (canSend) it.clickable(onClick = onSubmit) else it },
                contentAlignment = Alignment.Center,
            ) {
                if (submitting) {
                    LoadingIndicator()
                } else {
                    Glyph(
                        name = "send",
                        size = 18.dp,
                        color = if (canSend) Color.White else Ui.colors.textTertiary,
                    )
                }
            }
        }
    }
}

@Composable
private fun CommentLikesBadge(
    likeCount: Long,
    liked: Boolean,
    iconSize: Dp,
    textSp: Float = Ui.textMicro.value,
    enabled: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    if (!enabled && likeCount <= 0L && !liked) return
    val badgeShape = RoundedCornerShape(Ui.radiusFull)
    val baseMod = Modifier.clip(badgeShape)
    val clickMod = if (enabled && onClick != null) {
        baseMod
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 4.dp)
    } else {
        baseMod
    }
    Row(modifier = clickMod, verticalAlignment = Alignment.CenterVertically) {
        Glyph(
            name = "thumb_up",
            size = iconSize,
            color = if (liked) Ui.colors.accent else Ui.colors.textSecondary,
        )
        if (likeCount > 0L) {
            Spacer(Modifier.width(4.dp))
            BasicText(
                text = likeCount.toString(),
                style = uiText(
                    textSp.sp,
                    color = if (liked) Ui.colors.accent else Ui.colors.textSecondary,
                ),
                maxLines = 1,
            )
        }
    }
}

private fun commentMetaText(item: SongCommentItem): String = buildString {
    if (item.timeText.isNotEmpty()) append(item.timeText)
    if (item.ipLocation.isNotEmpty()) {
        if (isNotEmpty()) append(" · ")
        append(item.ipLocation)
    }
}
