package com.prworkspace.app.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.prworkspace.app.core.common.RelativeTime
import com.prworkspace.app.core.model.CheckState
import com.prworkspace.app.core.model.MergeabilityState
import com.prworkspace.app.core.model.PrSection
import com.prworkspace.app.core.model.ProviderType
import com.prworkspace.app.core.model.PullRequestItem
import com.prworkspace.app.core.model.Workspace
import com.prworkspace.app.core.model.WorkspaceHealth
import com.prworkspace.app.ui.theme.LocalSemantic

@Composable
fun SectionHeader(title: String, count: Int, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(text = title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Surface(
            color = MaterialTheme.colorScheme.secondaryContainer,
            shape = RoundedCornerShape(10.dp),
        ) {
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
fun CollapsibleSectionHeader(
    title: String,
    count: Int,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    testTag: String? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .semantics {
                contentDescription = "$title, ${if (expanded) "expanded" else "collapsed"}, $count pull requests"
            }
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = if (expanded) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        Surface(
            color = MaterialTheme.colorScheme.secondaryContainer,
            shape = RoundedCornerShape(10.dp),
        ) {
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PullRequestRowCard(
    item: PullRequestItem,
    nowMillis: Long,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    sectionTitleOverride: String? = null,
) {
    val pr = item.pr
    val semantic = LocalSemantic
    val needsAttention = item.section == PrSection.NEEDS_ATTENTION
    val sectionTitle = sectionTitleOverride ?: item.section.displayTitle

    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clickable(onClick = onClick)
            .semantics { contentDescription = "$sectionTitle: ${pr.title} in ${pr.repositoryFullName}" },
        colors = CardDefaults.cardColors(
            containerColor = if (needsAttention) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surface,
        ),
        border = if (needsAttention) androidx.compose.foundation.BorderStroke(1.dp, semantic.attention.copy(alpha = 0.45f)) else null,
    ) {
        Column(Modifier.padding(12.dp)) {
            if (needsAttention) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Outlined.WarningAmber,
                        contentDescription = "Needs attention",
                        tint = semantic.attention,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "Changes requested",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = semantic.attention,
                    )
                }
                Spacer(Modifier.height(4.dp))
            }

            Text(
                text = pr.title.ifBlank { "(untitled)" },
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )

            Spacer(Modifier.height(4.dp))
            Text(
                text = "${pr.repositoryFullName} #${pr.number}  •  ${pr.sourceBranch} → ${pr.targetBranch}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            Spacer(Modifier.height(6.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!pr.authorAvatarUrl.isNullOrBlank()) {
                        AsyncImage(
                            model = pr.authorAvatarUrl,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        text = pr.authorLogin,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text("•", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    text = item.workspace.displayName,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = RelativeTime.format(pr.updatedAt, nowMillis),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // Badges row: draft, mergeability, review, check summary (always icon + text, never color alone).
            FlowRow(
                modifier = Modifier.padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (pr.isDraft) StatusPill("Draft", Icons.Outlined.Info)
                when (pr.mergeability) {
                    MergeabilityState.CONFLICTED -> StatusPill("Conflicts", Icons.Outlined.ErrorOutline, tint = MaterialTheme.colorScheme.error)
                    MergeabilityState.CHECKING -> StatusPill("Checking merge…", Icons.Outlined.Sync)
                    MergeabilityState.BLOCKED -> StatusPill("Blocked by rules", Icons.Outlined.Build)
                    MergeabilityState.READY -> StatusPill("Mergeable", Icons.Outlined.CheckCircle)
                    MergeabilityState.UNKNOWN -> {}
                }
                pr.reviewSummary?.let { rs ->
                    if (rs.changesRequested > 0 && item.section != PrSection.NEEDS_ATTENTION) {
                        StatusPill("${rs.changesRequested} changes requested", Icons.Outlined.WarningAmber)
                    } else if (rs.approvals > 0) {
                        StatusPill("${rs.approvals} approved", Icons.Outlined.CheckCircle)
                    }
                }
                pr.checkSummary?.let { cs ->
                    when (cs.state) {
                        CheckState.SUCCESS -> StatusPill("Checks passed", Icons.Outlined.CheckCircle)
                        CheckState.FAILURE -> StatusPill("Checks failed", Icons.Outlined.ErrorOutline)
                        CheckState.PENDING -> StatusPill("Checks pending", Icons.Outlined.Sync)
                        CheckState.UNKNOWN -> {}
                    }
                }
            }
        }
    }
}


@Composable
private fun StatusPill(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, tint: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(13.dp))
        Spacer(Modifier.width(3.dp))
        Text(text, style = MaterialTheme.typography.labelSmall, color = tint)
    }
}

@Composable
fun WorkspaceHealthChip(health: WorkspaceHealth, modifier: Modifier = Modifier) {
    val (icon, label) = when (health) {
        WorkspaceHealth.HEALTHY -> Icons.Outlined.CheckCircle to "Synced"
        WorkspaceHealth.SYNCING -> Icons.Outlined.Sync to "Syncing"
        WorkspaceHealth.TOKEN_EXPIRED -> Icons.Outlined.WarningAmber to "Token expired"
        WorkspaceHealth.NO_PERMISSION -> Icons.Outlined.WarningAmber to "No permission"
        WorkspaceHealth.OFFLINE -> Icons.Outlined.WarningAmber to "Offline (stale)"
        WorkspaceHealth.STALE -> Icons.Outlined.WarningAmber to "Stale"
        WorkspaceHealth.ERROR -> Icons.Outlined.ErrorOutline to "Error"
        WorkspaceHealth.UNKNOWN -> Icons.Outlined.Info to "Not synced"
    }
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(4.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

fun providerLabel(type: ProviderType): String = when (type) {
    ProviderType.GITHUB -> "GitHub"
    ProviderType.BITBUCKET -> "Bitbucket"
}

fun workspaceAccountLine(w: Workspace): String =
    "${providerLabel(w.provider)} • ${w.accountDisplayName}"
