package com.hanestl.flule34.account

import com.hanestl.flule34.*
import com.hanestl.flule34.R
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material.icons.outlined.ThumbDown
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import android.widget.Toast
import androidx.compose.runtime.saveable.rememberSaveable

internal data class CommentReply(val target: Comment, val rootId: String = target.id) {
    fun afterSend(rows: List<Comment>) = rows.map { row ->
        if (row.id == rootId) row.copy(replies = row.replies + 1) else row
    }

    suspend fun refresh(threads: ReplyThreads, fetch: suspend (String?) -> List<Comment>) {
        threads.refresh(rootId, fetch)
    }
}

internal data class DiscussionDraft(val text: String = "", val reply: CommentReply? = null)

// Restore the destination together with the text, never the original comment body or avatar.
internal val discussionDraftSaver = androidx.compose.runtime.saveable.listSaver<DiscussionDraft, String>(
    save = { draft ->
        val reply = draft.reply
        if (reply == null) listOf(draft.text)
        else listOf(draft.text, reply.rootId, reply.target.id, reply.target.author)
    },
    restore = { parts ->
        when (parts.size) {
            1 -> DiscussionDraft(parts[0])
            4 -> DiscussionDraft(parts[0], CommentReply(Comment(parts[2], parts[3], "", "", ""), parts[1]))
            else -> null
        }
    },
)

// The POST is final even if reloading its counts and flags fails. A read started
// before the last vote cannot unlock the old row. Tasks serializes user writes.
internal class TopLevelVotes {
    private val pending = mutableStateMapOf<String, Unit>()
    private var revision = 0L

    fun canVote(id: String) = id !in pending

    suspend fun submit(id: String, write: suspend () -> Unit): Boolean {
        if (!canVote(id)) return false
        write()
        revision++
        pending[id] = Unit
        return true
    }

    suspend fun read(fetch: suspend () -> List<Comment>): List<Comment>? {
        val started = revision
        val rows = fetch()
        if (started != revision) return null
        pending.clear()
        return rows
    }
}

// Keep the warm read independent of the write queue. Once superseded, neither a late
// result nor its retry prompt belongs to the current discussion.
internal class CachedDiscussionRead {
    private var active by mutableStateOf<Tasks?>(null)
    val failure get() = active?.takeIf { it.error != 0 }

    fun start(scope: CoroutineScope, fetch: suspend () -> List<Comment>, publish: (List<Comment>) -> Unit) {
        val read = Tasks(scope)
        active = read
        read.launchRead {
            val fresh = fetch()
            if (active === read) {
                retire()
                publish(fresh)
            }
        }
    }

    fun retire() { active = null }
}

// Inserting a new comment must not invalidate every subsequent lazy item. Only
// repeated (including empty) IDs need a per-ID occurrence, never an absolute index.
internal class DiscussionRows(val comments: List<Comment>) {
    val keys = run {
        val counts = mutableMapOf<String, Int>()
        comments.map { row ->
            val n = counts.getOrDefault(row.id, 0)
            counts[row.id] = n + 1
            "${row.id.length}:${row.id}:$n"
        }
    }
}

internal class ReplyThreads {
    private val cached = mutableStateMapOf<String, DiscussionRows>()
    private val collapsed = mutableStateMapOf<String, Boolean>()
    private val reads = mutableStateMapOf<String, Tasks>()

    fun expandedRows(id: String): DiscussionRows? = if (collapsed.containsKey(id)) null else cached[id]
    fun visible(id: String): List<Comment>? = expandedRows(id)?.comments
    fun request(id: String): Tasks? = if (collapsed.containsKey(id)) null else reads[id]

    fun toggleCached(id: String): Boolean {
        if (!cached.containsKey(id) && !reads.containsKey(id)) return false
        if (collapsed.remove(id) == null) collapsed[id] = true
        return true
    }

    fun toggle(id: String, scope: CoroutineScope, fetch: suspend (String?) -> List<Comment>) {
        if (toggleCached(id)) return
        reload(id, scope, fetch)
    }

    // A successful write is final. Retry only its thread read and keep old replies visible.
    fun reload(id: String, scope: CoroutineScope, fetch: suspend (String?) -> List<Comment>) =
        reload(id, scope, fetch, 0)

    fun reload(id: String, scope: CoroutineScope, fetch: suspend (String?) -> List<Comment>,
               failureMessage: Int) {
        collapsed.remove(id)
        val read = Tasks(scope)
        reads[id] = read
        read.launchRead(failureMessage) {
            val children = fetch(id)
            // A refresh or account change may have retired this read, even for the same ID.
            if (reads[id] === read) {
                cached[id] = DiscussionRows(children)
                reads.remove(id)
            }
        }
    }

    suspend fun refresh(id: String, fetch: suspend (String?) -> List<Comment>) {
        reads.remove(id)
        cached[id] = DiscussionRows(fetch(id))
        collapsed.remove(id)
    }

    fun refreshExpanded(rows: List<Comment>, scope: CoroutineScope, fetch: suspend (String?) -> List<Comment>) {
        retain(rows)
        // Drop folded reads too: a late result must not repopulate an invalidated cache.
        for (id in collapsed.keys) {
            cached.remove(id)
            reads.remove(id)
        }
        collapsed.clear()
        for (id in cached.keys + reads.keys) reload(id, scope, fetch)
    }

    fun retain(rows: List<Comment>) {
        val ids = rows.mapTo(mutableSetOf()) { it.id }
        cached.keys.retainAll(ids)
        collapsed.keys.retainAll(ids)
        reads.keys.retainAll(ids)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Comments(api: AccountApi, video: Video, initialRows: List<Comment>?, list: LazyListState,
                      pendingActions: Tasks? = null, retryActions: () -> Unit = {},
                      owner: String? = null, sessionActive: (() -> Boolean)? = null, revision: Int = 0,
                      send: suspend (DiscussionDraft) -> Unit = {
                          api.comment(video, it.text, it.reply?.target, it.reply?.rootId)
                      },
                      fetch: suspend (String?) -> List<Comment> = { parent -> api.comments(video, parent) }) =
    key(video.site, video.id) {
        // Expiry can remove the owner before the failed send resumes. Keep just the draft
        // across that gap; a different signed-in owner starts with a clean editor.
        var lastOwner by rememberSaveable { mutableStateOf(owner) }
        if (owner != null && owner != lastOwner) SideEffect { lastOwner = owner }
        val draftState = key(owner ?: lastOwner) {
            rememberSaveable(stateSaver = discussionDraftSaver) { mutableStateOf(DiscussionDraft()) }
        }
        key(owner, revision) {
            OwnerComments(api, video, initialRows, list, pendingActions, retryActions, owner, sessionActive,
                draftState, send, fetch)
        }
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OwnerComments(api: AccountApi, video: Video, initialRows: List<Comment>?, list: LazyListState,
                          pendingActions: Tasks?, retryActions: () -> Unit, owner: String?, sessionActive: (() -> Boolean)?,
                          draftState: MutableState<DiscussionDraft>, send: suspend (DiscussionDraft) -> Unit,
                          fetch: suspend (String?) -> List<Comment>) {
    val context = LocalContext.current
    val hanime = api.site == Site.HANIME
    val prefs = (context.applicationContext as HaruApp).prefs
    val tasks = rememberTasks()
    val restored = remember(initialRows) { initialRows ?: api.cachedComments(video, owner) }
    var rows by remember(initialRows) { mutableStateOf(restored.orEmpty()) }
    val roots = remember(rows) { DiscussionRows(rows) }
    var loaded by remember(initialRows) { mutableStateOf(restored != null) }
    val replyScope = rememberCoroutineScope()
    val replies = remember { ReplyThreads() }
    val votes = remember { TopLevelVotes() }
    var draft by draftState
    var report by remember { mutableStateOf<Comment?>(null) }
    var login by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val input = remember { FocusRequester() }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    fun signedIn() = !owner.isNullOrBlank() &&
        (sessionActive?.invoke() ?: (prefs.getString("account_${api.site.name}_id", null) == owner))
    fun requireAccount(action: () -> Unit) { if (signedIn()) action() else login = true }
    fun startReply(target: CommentReply) = requireAccount {
        draft = draft.copy(reply = target)
        // A second tap on the same reply must also reopen a dismissed keyboard.
        input.requestFocus()
        keyboard?.show()
    }
    val background = remember(initialRows) { CachedDiscussionRead() }
    suspend fun load(refreshReplies: Boolean = false) {
        background.retire()
        rows = votes.read { fetch(null) } ?: return
        loaded = true
        if (refreshReplies) replies.refreshExpanded(rows, replyScope, fetch) else replies.retain(rows)
    }
    val refresh = { tasks.launchRead { load(refreshReplies = true) } }
    // A cached empty discussion is a hit too. Keep the manual refresh and write queue free.
    LaunchedEffect(initialRows, pendingActions) {
        if (initialRows == null && pendingActions == null) {
            if (restored == null) refresh() else background.start(replyScope, { fetch(null) }) { fresh ->
                rows = fresh
                replies.retain(fresh)
            }
        }
    }
    LaunchedEffect(list.isScrollInProgress) { if (list.isScrollInProgress) focus.clearFocus() }
    fun vote(comment: Comment, root: Comment?, positive: Boolean) = requireAccount {
        tasks.launchTask {
            if (!signedIn()) requireLogin()
            if (root == null) {
                if (votes.submit(comment.id) { api.vote(video, comment, positive) }) {
                    background.retire()
                    tasks.readAfterWrite(R.string.discussion_vote_refresh_failed) { load() }
                }
            } else {
                api.vote(video, comment, positive)
                replies.reload(root.id, replyScope, fetch, R.string.discussion_vote_refresh_failed)
            }
        }
    }
    Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        val request = when {
            tasks.busy || tasks.error != 0 -> tasks
            pendingActions != null -> pendingActions
            else -> background.failure ?: tasks
        }
        val retry = if (request === pendingActions) retryActions else refresh
        val contextualError = request.error != 0 &&
            (request.failureMessage != 0 || request.error != R.string.account_failure)
        val inlineRetry = request.error != 0 && !contextualError && (!loaded || request.canRetryRead)
        val player = LocalCommentPlayer.current
        PullToRefreshBox(isRefreshing = tasks.busy && !tasks.writing && rows.isNotEmpty(), onRefresh = retry,
            modifier = Modifier.weight(1f).fillMaxWidth().pointerInput(focus) {
                detectTapGestures(onTap = { focus.clearFocus() })
            }, contentAlignment = Alignment.Center) {
            // Empty and error states also need a scrollable child for pull-to-refresh and player drags.
            // Catch a drag crossing the top before refresh consumes its post-scroll remainder.
            val listModifier = if (player == null) Modifier else Modifier.nestedScroll(player)
            LazyColumn(listModifier.fillMaxSize(), state = list) {
                if (rows.isEmpty() && request.error == 0 && (!loaded || request.busy)) {
                    item(key = "loading", contentType = "skeleton") { DiscussionSkeleton() }
                } else if (rows.isEmpty()) {
                    item(key = "empty") {
                        Box(Modifier.fillParentMaxSize(), contentAlignment = Alignment.Center) {
                            when {
                                contextualError -> request.Status(api.site, retry)
                                inlineRetry -> OutlinedButton(onClick = { request.retryOr(retry) }) {
                                    Icon(Icons.Default.Refresh, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text(stringResource(R.string.discussion_retry))
                                }
                                else -> Text(stringResource(R.string.discussion_empty))
                            }
                        }
                    }
                } else {
                    roots.comments.forEachIndexed { index, row ->
                        val rootKey = "root:${roots.keys[index]}"
                        val children = replies.expandedRows(row.id)
                        val read = replies.request(row.id)
                        val expanded = children != null || read != null
                        item(key = rootKey, contentType = "root") {
                            Box(Modifier.padding(bottom = if (expanded) 0.dp else 10.dp)) {
                                CommentBody(row, api.site, !tasks.busy, { startReply(CommentReply(row)) },
                                    { requireAccount { report = row } }, { vote(row, null, it) },
                                    canVote = votes.canVote(row.id), expanded = expanded,
                                    toggle = { replies.toggle(row.id, replyScope, fetch) })
                            }
                        }
                        if (read != null) item(key = "status:$rootKey", contentType = "status") {
                            Column(Modifier.padding(start = 42.dp, bottom = 10.dp)) {
                                read.Status(api.site) { read.retryOr(refresh) }
                            }
                        }
                        if (children != null) itemsIndexed(children.comments,
                            key = { position, _ -> "reply:$rootKey:${children.keys[position]}" },
                            contentType = { _, _ -> "reply" }) { position, child ->
                            Box(Modifier.padding(start = 32.dp, bottom = if (position == children.comments.lastIndex) 10.dp else 0.dp)) {
                                CommentBody(child, api.site, !tasks.busy && read == null, { startReply(CommentReply(child, row.id)) },
                                    { requireAccount { report = child } }, { vote(child, row, it) })
                            }
                        }
                    }
                }
            }
        }
        if (request.error != 0 && (rows.isNotEmpty() || (!contextualError && !inlineRetry))) {
            request.Status(api.site, retry)
        }
        Spacer(Modifier.height(6.dp))
        if (!signedIn()) {
            OutlinedButton(onClick = { login = true }) {
                Icon(Icons.AutoMirrored.Filled.Login, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.discussion_login, api.site.label))
            }
        } else {
            draft.reply?.target?.let { target ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.account_reply) + " " + target.author, Modifier.weight(1f),
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Tool(Icons.Default.Close, R.string.discussion_cancel_reply, !tasks.busy) {
                        draft = draft.copy(reply = null)
                        focus.clearFocus()
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                CommentDraftField(draft.text, { draft = draft.copy(text = it) }, draft.reply != null, !tasks.busy,
                    Modifier.weight(1f).focusRequester(input))
                Spacer(Modifier.width(6.dp))
                FilledIconButton(enabled = draft.text.isNotBlank() && !tasks.busy, onClick = {
                    val submitted = draft
                    val reply = submitted.reply
                    tasks.launchTask(R.string.discussion_send_unconfirmed) {
                        if (!signedIn()) requireLogin()
                        send(submitted)
                        if (draft == submitted) draft = DiscussionDraft()
                        focus.clearFocus()
                        if (hanime) {
                            background.retire()
                            if (reply == null) {
                                tasks.readAfterWrite(R.string.discussion_sent_refresh_failed) { load() }
                            } else {
                                rows = reply.afterSend(rows)
                                replies.reload(reply.rootId, replyScope, fetch, R.string.discussion_sent_refresh_failed)
                            }
                        } else Toast.makeText(context, R.string.account_review, Toast.LENGTH_LONG).show()
                    }
                }) {
                    if (tasks.writing && tasks.failureMessage == R.string.discussion_send_unconfirmed) {
                        val label = stringResource(R.string.account_send)
                        CircularProgressIndicator(Modifier.size(20.dp).semantics { contentDescription = label }, strokeWidth = 2.dp)
                    } else Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.account_send))
                }
            }
        }
    }
    if (login) LoginDialog(api.site, { login = false }) {
        login = false
        replies.retain(emptyList())
        refresh()
    }
    report?.let { target ->
        val sending = rememberTasks()
        var text by rememberSaveable(target.id) { mutableStateOf("") }
        val dismiss = { report = null }
        val label = R.string.account_report
        AlertDialog(onDismissRequest = { if (!sending.busy) dismiss() }, title = { Text(stringResource(label) + " · ${target.author}") },
            text = {
                Column {
                    OutlinedTextField(text, { text = it }, maxLines = 5, label = { Text(stringResource(label)) })
                    sending.Status(api.site) { sending.error = 0 }
                }
            },
            confirmButton = {
                TextButton(enabled = !sending.busy && text.isNotBlank(), onClick = {
                    sending.launchTask {
                        if (!signedIn()) requireLogin()
                        api.report(video, target, text)
                        Toast.makeText(context, R.string.account_done, Toast.LENGTH_SHORT).show()
                        dismiss()
                    }
                }) { Text(stringResource(R.string.account_send)) }
            }, dismissButton = { TextButton(dismiss, enabled = !sending.busy) { Text(stringResource(android.R.string.cancel)) } })
    }
}

@Composable
private fun DiscussionSkeleton() {
    val label = stringResource(R.string.discussion_loading)
    val color = MaterialTheme.colorScheme.surfaceContainerHighest
    val shape = RoundedCornerShape(6.dp)
    Column(Modifier.fillMaxWidth().semantics { contentDescription = label },
        verticalArrangement = Arrangement.spacedBy(20.dp)) {
        repeat(4) { index ->
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Spacer(Modifier.size(32.dp).background(color, CircleShape))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Spacer(Modifier.fillMaxWidth(.32f).height(12.dp).background(color, shape))
                    Spacer(Modifier.fillMaxWidth(.9f).height(14.dp).background(color, shape))
                    Spacer(Modifier.fillMaxWidth(if (index % 2 == 0) .54f else .72f).height(14.dp).background(color, shape))
                }
            }
        }
    }
}

@Composable
internal fun CommentDraftField(draft: String, update: (String) -> Unit, replying: Boolean,
                               enabled: Boolean, modifier: Modifier = Modifier) {
    val player = LocalCommentPlayer.current
    var focused by remember { mutableStateOf(false) }
    DisposableEffect(player) { onDispose { player?.composingComment = false } }
    OutlinedTextField(draft, update, modifier.onFocusChanged {
        focused = it.isFocused
        player?.composingComment = focused
    }, maxLines = if (focused || replying) 4 else 1, enabled = enabled, placeholder = {
        Text(stringResource(if (replying) R.string.discussion_reply_hint else R.string.discussion_comment_hint))
    })
}

@Composable
private fun CommentBody(comment: Comment, site: Site, enabled: Boolean, reply: () -> Unit,
                        report: () -> Unit, vote: (Boolean) -> Unit, canVote: Boolean = true,
                        expanded: Boolean = false, toggle: (() -> Unit)? = null) {
    val actions = site == Site.HANIME && comment.id.isNotBlank()
    Row(Modifier.fillMaxWidth().padding(bottom = if (toggle == null) 8.dp else 0.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SiteAvatar(site, comment.avatar, 32, Icons.Default.Person)
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(comment.author.ifBlank { stringResource(R.string.account_anonymous) }, Modifier.weight(1f),
                    style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(comment.date, style = MaterialTheme.typography.bodySmall)
                if (actions) IconButton(onClick = report, enabled = enabled, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Outlined.Flag, stringResource(R.string.account_report), Modifier.size(18.dp))
                }
            }
            if (site == Site.R34) Spacer(Modifier.height(2.dp))
            Text(comment.text, style = MaterialTheme.typography.bodyMedium)
            if (actions) Spacer(Modifier.height(2.dp))
            if (actions) Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                IconToggleButton(comment.liked, { vote(true) }, enabled = enabled && canVote) {
                    Icon(if (comment.liked) Icons.Default.ThumbUp else Icons.Outlined.ThumbUp, stringResource(R.string.account_like), Modifier.size(18.dp))
                }
                if (comment.likes > 0) Text(comment.likes.toString())
                IconToggleButton(comment.disliked, { vote(false) }, enabled = enabled && canVote) {
                    Icon(if (comment.disliked) Icons.Default.ThumbDown else Icons.Outlined.ThumbDown, stringResource(R.string.account_dislike), Modifier.size(18.dp))
                }
                TextButton(onClick = reply, enabled = enabled) { Text(stringResource(R.string.account_reply)) }
                if (toggle != null && (expanded || comment.replies > 0)) TextButton(onClick = toggle, enabled = enabled) {
                    Text(if (expanded) stringResource(R.string.account_collapse)
                         else pluralStringResource(R.plurals.account_replies, comment.replies, comment.replies))
                }
            }
        }
    }
}
