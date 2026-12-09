package studio.dxr.pluginstudio.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.ViewTimeline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import studio.dxr.pluginstudio.data.ProjectEntity
import studio.dxr.pluginstudio.data.ProjectSummaryRow
import studio.dxr.pluginstudio.playback.GlobalTransportMath
import studio.dxr.pluginstudio.ui.responsive.LocalStudioScreenConfig
import studio.dxr.pluginstudio.ui.theme.ElectricBlue
import studio.dxr.pluginstudio.ui.theme.ElectricBlueBright
import studio.dxr.pluginstudio.ui.theme.ElectricBlueContainer
import studio.dxr.pluginstudio.ui.theme.StatusSupported
import studio.dxr.pluginstudio.ui.theme.StatusSupportedBg
import studio.dxr.pluginstudio.ui.theme.StatusUnsupported
import studio.dxr.pluginstudio.ui.theme.StudioBorderStrong
import studio.dxr.pluginstudio.ui.theme.StudioBorderSubtle
import studio.dxr.pluginstudio.ui.theme.StudioNavyContainer
import studio.dxr.pluginstudio.ui.theme.StudioNavyDeep
import studio.dxr.pluginstudio.ui.theme.StudioNavySurface
import studio.dxr.pluginstudio.ui.theme.StudioObsidian
import studio.dxr.pluginstudio.ui.theme.StudioTextPrimary
import studio.dxr.pluginstudio.ui.theme.StudioTextSecondary
import studio.dxr.pluginstudio.ui.theme.VividVioletBright
import studio.dxr.pluginstudio.ui.theme.VividVioletContainer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val TIME_SIGNATURE_PRESETS = listOf(
    4 to 4,
    3 to 4,
    6 to 8
)

/**
 * DXR Plugin Studio — Phase 3.6 Room-backed Project Browser Screen.
 *
 * Allows creating, opening, renaming, duplicating, and safely deleting multiple independent
 * Arrangement projects persisted in Room without deleting original user audio files on storage.
 */
@Composable
fun ProjectBrowserScreen(
    projects: List<ProjectSummaryRow>,
    activeProjectId: String?,
    onBackClick: () -> Unit,
    onCreateProject: (name: String, bpm: Int, beatsPerBar: Int, beatUnit: Int) -> Unit,
    onOpenProject: (projectId: String) -> Unit,
    onRenameProject: (projectId: String, newName: String) -> Unit,
    onDuplicateProject: (projectId: String) -> Unit,
    onDeleteProject: (projectId: String) -> Unit,
    onOpenScreenMode: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val screenConfig = LocalStudioScreenConfig.current
    var showCreateDialog by remember { mutableStateOf(false) }
    var projectToRename by remember { mutableStateOf<ProjectEntity?>(null) }
    var projectToDelete by remember { mutableStateOf<ProjectEntity?>(null) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(StudioObsidian)
    ) {
        // Header Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(StudioNavySurface)
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                IconButton(
                    onClick = onBackClick,
                    modifier = Modifier.testTag("project_browser_back")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = StudioTextPrimary
                    )
                }
                Icon(
                    imageVector = Icons.Filled.FolderOpen,
                    contentDescription = null,
                    tint = ElectricBlueBright,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(8.dp))
                Column {
                    Text(
                        text = "Projects",
                        style = MaterialTheme.typography.titleMedium,
                        color = StudioTextPrimary,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${projects.size} saved arrangement${if (projects.size == 1) "" else "s"} · Room SQLite",
                        style = MaterialTheme.typography.labelSmall,
                        color = StudioTextSecondary,
                        maxLines = 1
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                IconButton(
                    onClick = onOpenScreenMode,
                    modifier = Modifier.testTag("projects_screen_mode_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.AspectRatio,
                        contentDescription = "Screen Mode and UI Scaling",
                        tint = ElectricBlueBright
                    )
                }
                Button(
                    onClick = { showCreateDialog = true },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ElectricBlue,
                        contentColor = StudioObsidian
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.testTag("project_browser_new_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "New Project",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        if (projects.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("project_browser_empty_state"),
                    color = StudioNavySurface,
                    border = BorderStroke(1.dp, StudioBorderStrong),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.LibraryMusic,
                            contentDescription = null,
                            tint = ElectricBlueBright,
                            modifier = Modifier.size(40.dp)
                        )
                        Text(
                            text = "No Saved Projects Yet",
                            style = MaterialTheme.typography.titleMedium,
                            color = StudioTextPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Create an arrangement project to persist tracks, WAV clip placements, tempo, time signature, and mute/solo states permanently on your device.",
                            style = MaterialTheme.typography.bodySmall,
                            color = StudioTextSecondary
                        )
                        Button(
                            onClick = { showCreateDialog = true },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ElectricBlue,
                                contentColor = StudioObsidian
                            ),
                            modifier = Modifier.testTag("project_browser_create_first_button")
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Create First Project", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(screenConfig.contentPadding),
                verticalArrangement = Arrangement.spacedBy(screenConfig.panelSpacing)
            ) {
                if (screenConfig.useTwoColumnCards) {
                    val rows = projects.chunked(2)
                    items(items = rows, key = { row -> row.joinToString("_") { it.project.id } }) { rowProjects ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(screenConfig.panelSpacing)
                        ) {
                            rowProjects.forEach { summary ->
                                val project = summary.project
                                val isActive = project.id == activeProjectId
                                Box(modifier = Modifier.weight(1f)) {
                                    ProjectSummaryCard(
                                        summary = summary,
                                        isActive = isActive,
                                        onOpen = { onOpenProject(project.id) },
                                        onRename = { projectToRename = project },
                                        onDuplicate = { onDuplicateProject(project.id) },
                                        onDelete = { projectToDelete = project }
                                    )
                                }
                            }
                            if (rowProjects.size == 1) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                } else {
                    items(items = projects, key = { it.project.id }) { summary ->
                        val project = summary.project
                        val isActive = project.id == activeProjectId
                        ProjectSummaryCard(
                            summary = summary,
                            isActive = isActive,
                            onOpen = { onOpenProject(project.id) },
                            onRename = { projectToRename = project },
                            onDuplicate = { onDuplicateProject(project.id) },
                            onDelete = { projectToDelete = project }
                        )
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        CreateProjectDialog(
            onDismiss = { showCreateDialog = false },
            onConfirm = { name, bpm, bpb, unit ->
                showCreateDialog = false
                onCreateProject(name, bpm, bpb, unit)
            }
        )
    }

    projectToRename?.let { target ->
        RenameProjectDialog(
            initialName = target.name,
            onDismiss = { projectToRename = null },
            onConfirm = { newName ->
                projectToRename = null
                onRenameProject(target.id, newName)
            }
        )
    }

    projectToDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { projectToDelete = null },
            containerColor = StudioNavySurface,
            title = {
                Text(
                    text = "Delete \"${target.name}\"?",
                    color = StudioTextPrimary,
                    style = MaterialTheme.typography.titleMedium
                )
            },
            text = {
                Text(
                    text = "This removes the project, its tracks, and clip layout from the database. Original audio files on your device will not be deleted.",
                    color = StudioTextSecondary,
                    style = MaterialTheme.typography.bodySmall
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val id = target.id
                        projectToDelete = null
                        onDeleteProject(id)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = StatusUnsupported,
                        contentColor = StudioObsidian
                    ),
                    modifier = Modifier.testTag("project_delete_confirm_button")
                ) {
                    Text("Delete Project", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { projectToDelete = null }) {
                    Text("Cancel", color = StudioTextSecondary)
                }
            }
        )
    }
}

@Composable
private fun ProjectSummaryCard(
    summary: ProjectSummaryRow,
    isActive: Boolean,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit
) {
    val project = summary.project
    val formattedModified = remember(project.lastModifiedAt) {
        formatProjectTimestamp(project.lastModifiedAt)
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onOpen)
            .testTag("project_card_${project.id}"),
        color = StudioNavySurface,
        border = BorderStroke(
            width = if (isActive) 1.5.dp else 1.dp,
            color = if (isActive) ElectricBlueBright else StudioBorderSubtle
        ),
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.ViewTimeline,
                        contentDescription = null,
                        tint = if (isActive) StatusSupported else ElectricBlueBright,
                        modifier = Modifier.size(20.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = project.name,
                            style = MaterialTheme.typography.titleSmall,
                            color = StudioTextPrimary,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Modified $formattedModified",
                            style = MaterialTheme.typography.labelSmall,
                            color = StudioTextSecondary,
                            maxLines = 1
                        )
                    }
                }

                if (isActive) {
                    Surface(
                        color = StatusSupportedBg,
                        border = BorderStroke(1.dp, StatusSupported.copy(alpha = 0.5f)),
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = "ACTIVE",
                            style = MaterialTheme.typography.labelSmall,
                            color = StatusSupported,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                        )
                    }
                }
            }

            // Metadata chips row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ProjectMetaChip(text = "${project.bpm} BPM", accent = ElectricBlueBright, bg = ElectricBlueContainer)
                ProjectMetaChip(text = project.timeSignatureLabel, accent = VividVioletBright, bg = VividVioletContainer)
                ProjectMetaChip(text = "${summary.trackCount} trk · ${summary.clipCount} clips", accent = StudioTextPrimary, bg = StudioNavyDeep)
                ProjectMetaChip(
                    text = GlobalTransportMath.formatTimeShort(project.arrangementDurationMs),
                    accent = StudioTextSecondary,
                    bg = StudioNavyDeep
                )
            }

            // Action row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onOpen,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isActive) StudioNavyContainer else ElectricBlue,
                        contentColor = if (isActive) ElectricBlueBright else StudioObsidian
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("project_open_${project.id}")
                ) {
                    Text(
                        text = if (isActive) "Open Timeline" else "Open",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold
                    )
                }

                OutlinedButton(
                    onClick = onRename,
                    border = BorderStroke(1.dp, StudioBorderStrong),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier.testTag("project_rename_${project.id}")
                ) {
                    Icon(Icons.Filled.Edit, contentDescription = "Rename project", tint = StudioTextPrimary, modifier = Modifier.size(16.dp))
                }

                OutlinedButton(
                    onClick = onDuplicate,
                    border = BorderStroke(1.dp, StudioBorderStrong),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier.testTag("project_duplicate_${project.id}")
                ) {
                    Icon(Icons.Filled.ContentCopy, contentDescription = "Duplicate project", tint = ElectricBlueBright, modifier = Modifier.size(16.dp))
                }

                OutlinedButton(
                    onClick = onDelete,
                    border = BorderStroke(1.dp, StatusUnsupported.copy(alpha = 0.55f)),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier.testTag("project_delete_${project.id}")
                ) {
                    Icon(Icons.Filled.DeleteOutline, contentDescription = "Delete project", tint = StatusUnsupported, modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}

@Composable
private fun ProjectMetaChip(
    text: String,
    accent: androidx.compose.ui.graphics.Color,
    bg: androidx.compose.ui.graphics.Color
) {
    Surface(
        color = bg,
        border = BorderStroke(0.5.dp, StudioBorderSubtle),
        shape = RoundedCornerShape(6.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = accent,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
        )
    }
}

@Composable
private fun CreateProjectDialog(
    onDismiss: () -> Unit,
    onConfirm: (name: String, bpm: Int, beatsPerBar: Int, beatUnit: Int) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var bpm by remember { mutableIntStateOf(120) }
    var selectedSig by remember { mutableStateOf(4 to 4) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StudioNavySurface,
        title = {
            Text(
                text = "New Arrangement Project",
                color = StudioTextPrimary,
                style = MaterialTheme.typography.titleMedium
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Project Name") },
                    placeholder = { Text("e.g. Midnight Groove") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("project_create_name_input")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Tempo",
                        style = MaterialTheme.typography.labelMedium,
                        color = StudioTextSecondary
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        IconButton(onClick = { bpm = (bpm - 2).coerceAtLeast(40) }) {
                            Icon(Icons.Filled.Remove, contentDescription = "Decrease BPM", tint = StudioTextPrimary)
                        }
                        Text(
                            text = "$bpm BPM",
                            style = MaterialTheme.typography.labelLarge,
                            color = ElectricBlueBright,
                            fontWeight = FontWeight.Bold
                        )
                        IconButton(onClick = { bpm = (bpm + 2).coerceAtMost(240) }) {
                            Icon(Icons.Filled.Add, contentDescription = "Increase BPM", tint = StudioTextPrimary)
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Time Signature",
                        style = MaterialTheme.typography.labelMedium,
                        color = StudioTextSecondary
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TIME_SIGNATURE_PRESETS.forEach { preset ->
                            val selected = preset == selectedSig
                            Surface(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { selectedSig = preset },
                                color = if (selected) ElectricBlueContainer else StudioNavyDeep,
                                border = BorderStroke(1.dp, if (selected) ElectricBlueBright else StudioBorderSubtle),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text(
                                    text = "${preset.first}/${preset.second}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (selected) ElectricBlueBright else StudioTextPrimary,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val resolved = name.trim().ifEmpty { "DXR Arrangement" }
                    onConfirm(resolved, bpm, selectedSig.first, selectedSig.second)
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = ElectricBlue,
                    contentColor = StudioObsidian
                ),
                modifier = Modifier.testTag("project_create_confirm_button")
            ) {
                Text("Create", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = StudioTextSecondary)
            }
        }
    )
}

@Composable
private fun RenameProjectDialog(
    initialName: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var editedName by remember(initialName) { mutableStateOf(initialName) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StudioNavySurface,
        title = {
            Text(
                text = "Rename Project",
                color = StudioTextPrimary,
                style = MaterialTheme.typography.titleMedium
            )
        },
        text = {
            OutlinedTextField(
                value = editedName,
                onValueChange = { editedName = it },
                label = { Text("New Name") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("project_rename_input")
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    val clean = editedName.trim()
                    if (clean.isNotEmpty()) onConfirm(clean)
                },
                enabled = editedName.trim().isNotEmpty(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = ElectricBlue,
                    contentColor = StudioObsidian
                ),
                modifier = Modifier.testTag("project_rename_confirm_button")
            ) {
                Text("Save Name", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = StudioTextSecondary)
            }
        }
    )
}

private fun formatProjectTimestamp(epochMs: Long): String {
    if (epochMs <= 0L) return "Just now"
    return SimpleDateFormat("MMM d, yyyy · HH:mm", Locale.US).format(Date(epochMs))
}
