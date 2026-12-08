package haven.mobile.feature.community

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import haven.mobile.core.design.HavenSpacing
import haven.mobile.core.design.HavenTheme
import haven.mobile.core.design.component.AttestationBadge
import haven.mobile.core.design.component.AttestationState
import haven.mobile.core.design.component.ConfirmDialog
import haven.mobile.core.design.component.EmptyState
import haven.mobile.core.design.component.ErrorState
import haven.mobile.core.design.component.HavenSearchField
import haven.mobile.core.design.component.HavenTopBar
import haven.mobile.core.design.component.LibrarySkeleton
import haven.mobile.core.design.component.MediaRow
import haven.mobile.core.design.component.MonoIdentifier
import haven.mobile.core.domain.artworkFileFor
import haven.mobile.core.domain.signDisclosureBatchBody

/**
 * Community feed.
 *
 * Same rows as the library, one addition: every item carries its attestation verdict. That badge
 * is the entire point of this screen — a feed of content published by other wallets is only
 * useful if you can tell what has been signed by the canister and what has not.
 *
 * A failed verdict is called out with a banner above the list rather than being left to the
 * individual row, because "one of these items is lying to you" deserves more than a small chip.
 */
@Composable
fun CommunityScreen(
    navController: NavController,
    viewModel: CommunityViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsState()
    val batch by viewModel.unlockBatchState.collectAsState()

    Column(modifier = Modifier.fillMaxSize()) {
        HavenTopBar(
            title = "Community",
            subtitle = (uiState as? CommunityUiState.Ready)?.let { state ->
                val verified = state.attestations.values.count { it == AttestationState.VERIFIED }
                if (state.totalCount == 0) null else "$verified of ${state.totalCount} verified"
            },
            actions = {
                IconButton(
                    onClick = { navController.navigate(SHOUTBOX_ROUTE) },
                ) {
                    Icon(Icons.Default.Forum, contentDescription = "Shoutbox room")
                }
                IconButton(
                    onClick = { viewModel.refresh() },
                    enabled = uiState !is CommunityUiState.Loading,
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh feed")
                }
            },
        )

        when (val state = uiState) {
            CommunityUiState.Loading -> LibrarySkeleton()

            CommunityUiState.Disconnected -> EmptyState(
                icon = Icons.Default.Groups,
                title = "No wallet connected",
                body = "Connect a wallet to see what the communities it belongs to have published.",
            )

            is CommunityUiState.Error -> ErrorState(
                title = "Couldn't load the feed",
                message = state.message,
                onRetry = { viewModel.retry() },
            )

            is CommunityUiState.Ready -> {
                if (state.isRefreshing) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    )
                }

                Column(modifier = Modifier.padding(horizontal = HavenSpacing.gutter)) {
                    HavenSearchField(
                        value = state.query,
                        onValueChange = viewModel::setQuery,
                        placeholder = "Search the feed or a publisher",
                    )
                    Spacer(Modifier.height(HavenSpacing.md))
                }

                val failedCount = state.attestations.values.count { it == AttestationState.FAILED }
                if (failedCount > 0) {
                    UntrustedBanner(count = failedCount)
                }
                state.refreshError?.let { message ->
                    FeedNotice(
                        title = "Showing cached feed",
                        detail = message,
                        onDismiss = { viewModel.dismissRefreshError() },
                    )
                }

                when {
                    state.totalCount == 0 -> EmptyState(
                        icon = Icons.Default.Groups,
                        title = "No community content yet",
                        body = "Items published to the gates this wallet can open will show up here.",
                        actionLabel = "Check again",
                        onAction = { viewModel.refresh() },
                    )

                    state.items.isEmpty() -> EmptyState(
                        icon = Icons.Default.SearchOff,
                        title = "No matches",
                        body = "Nothing in the feed matches \u201c${state.query}\u201d.",
                        actionLabel = "Clear search",
                        onAction = { viewModel.setQuery("") },
                    )

                    else -> LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = HavenSpacing.xxl),
                    ) {
                        val gatedCount = state.items.count { it.isEncrypted }
                        if (gatedCount > 0) {
                            item {
                                UnlockAllHeader(
                                    batch = batch,
                                    gatedCount = gatedCount,
                                    onUnlockAll = { viewModel.unlockAll(state.items) },
                                    onDismiss = { viewModel.dismissUnlockBatch() },
                                )
                            }
                        }
                        items(items = state.items, key = { it.id }) { item ->
                            Column {
                                MediaRow(
                                    item = item,
                                    onClick = { navController.navigate("watch/${item.id}") },
                                    attestation = state.attestations[item.id],
                                    artworkFile = artworkFileFor(LocalContext.current.cacheDir, item.id),
                                )
                                Row(
                                    modifier = Modifier.padding(
                                        start = HavenSpacing.gutter + HavenSpacing.glyph + HavenSpacing.md,
                                        end = HavenSpacing.gutter,
                                        bottom = HavenSpacing.sm,
                                    ),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "Published by ",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    // `creator_handle` is the only human identity an entity carries, so
                                    // it is preferred over the address whenever the publisher set one.
                                    val handle = item.creatorHandle
                                    if (!handle.isNullOrBlank()) {
                                        Text(
                                            text = handle,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                    } else {
                                        MonoIdentifier(value = item.owner, head = 6, tail = 4)
                                    }
                                }
                                HorizontalDivider(
                                    modifier = Modifier.padding(start = HavenSpacing.gutter),
                                    thickness = HavenSpacing.hairline,
                                    color = MaterialTheme.colorScheme.outlineVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * One tap replaces N open-wait-back navigations: unlocks every gated row shown
 * with one signature per community gate. Afterwards unlocked rows open instantly
 * from the session key cache.
 */
@Composable
private fun UnlockAllHeader(
    batch: UnlockBatch?,
    gatedCount: Int,
    onUnlockAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    // Nothing signs from here without the guarantees in front of the reader
    // first — the same rule as the viewer's disclosure, because a batch tap
    // popping the wallet cold teaches the same blind-signing habit.
    var showSignDisclosure by remember { mutableStateOf(false) }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = HavenSpacing.gutter, vertical = HavenSpacing.sm),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(modifier = Modifier.padding(HavenSpacing.md)) {
            when (batch) {
                null -> {
                    Button(onClick = { showSignDisclosure = true }) {
                        Text("Unlock all ($gatedCount)")
                    }
                    Spacer(Modifier.height(HavenSpacing.xs))
                    Text(
                        text = "Your wallet will ask you to sign — once per community gate, " +
                            "however many of these $gatedCount share it — afterwards every " +
                            "row below opens instantly.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                is UnlockBatch.Working -> {
                    val fraction = batch.done.toFloat() / batch.total.coerceAtLeast(1).toFloat()
                    Text(
                        text = "Unlocking ${batch.done} of ${batch.total} — approve in your wallet…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(HavenSpacing.xs))
                    LinearProgressIndicator(
                        progress = { fraction.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                is UnlockBatch.Done -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (batch.failed == 0) {
                                "${batch.succeeded} unlocked — rows below open instantly."
                            } else {
                                "${batch.succeeded} unlocked, ${batch.failed} failed — " +
                                    "open a failed row to retry it alone."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Default.Close, contentDescription = "Dismiss unlock summary")
                        }
                    }
                }
            }
        }
    }

    if (showSignDisclosure) {
        ConfirmDialog(
            title = "Unlock all ($gatedCount)?",
            body = signDisclosureBatchBody(gatedCount),
            confirmLabel = "Sign to unlock",
            destructive = false,
            onConfirm = {
                showSignDisclosure = false
                onUnlockAll()
            },
            onDismiss = { showSignDisclosure = false },
        )
    }
}

/** Attestation failures are a trust event, not a formatting detail. */
@Composable
private fun UntrustedBanner(count: Int) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = HavenSpacing.gutter, vertical = HavenSpacing.sm),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.errorContainer,
    ) {
        Row(
            modifier = Modifier.padding(HavenSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AttestationBadge(state = AttestationState.FAILED, compact = true)
            Spacer(Modifier.width(HavenSpacing.md))
            Text(
                text = if (count == 1) {
                    "1 item failed its attestation check. Treat it as untrusted."
                } else {
                    "$count items failed their attestation check. Treat them as untrusted."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
    }
}

@Composable
private fun FeedNotice(
    title: String,
    detail: String,
    onDismiss: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = HavenSpacing.gutter, vertical = HavenSpacing.sm),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            modifier = Modifier.padding(start = HavenSpacing.md, end = HavenSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = HavenSpacing.sm),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = detail,
                    style = HavenTheme.text.monoSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                )
            }
            Spacer(Modifier.width(HavenSpacing.sm))
            IconButton(onClick = onDismiss, modifier = Modifier.size(HavenSpacing.touchTarget)) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Dismiss",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
