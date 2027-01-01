package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.AltRoute
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.automirrored.outlined.CallMerge
import androidx.compose.material.icons.automirrored.outlined.ChromeReaderMode
import androidx.compose.material.icons.automirrored.outlined.CompareArrows
import androidx.compose.material.icons.automirrored.outlined.FactCheck
import androidx.compose.material.icons.automirrored.outlined.FormatAlignLeft
import androidx.compose.material.icons.automirrored.outlined.LibraryBooks
import androidx.compose.material.icons.automirrored.outlined.ManageSearch
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.automirrored.outlined.NoteAdd
import androidx.compose.material.icons.automirrored.outlined.PlaylistAddCheck
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.automirrored.outlined.Rule
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.AddTask
import androidx.compose.material.icons.outlined.Analytics
import androidx.compose.material.icons.outlined.AssignmentTurnedIn
import androidx.compose.material.icons.outlined.Audiotrack
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.Balance
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Cached
import androidx.compose.material.icons.outlined.Calculate
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.CenterFocusStrong
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material.icons.outlined.Commit
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material.icons.outlined.Construction
import androidx.compose.material.icons.outlined.Contacts
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentPasteSearch
import androidx.compose.material.icons.outlined.Create
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.DataObject
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.DeveloperBoard
import androidx.compose.material.icons.outlined.DeveloperMode
import androidx.compose.material.icons.outlined.Difference
import androidx.compose.material.icons.outlined.Directions
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.DomainVerification
import androidx.compose.material.icons.outlined.DownloadForOffline
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.FilterAlt
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.FindInPage
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.ForkRight
import androidx.compose.material.icons.outlined.FormatQuote
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.GridOn
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Handyman
import androidx.compose.material.icons.outlined.Healing
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Hotel
import androidx.compose.material.icons.outlined.HourglassBottom
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.ImageSearch
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.InstallDesktop
import androidx.compose.material.icons.outlined.IntegrationInstructions
import androidx.compose.material.icons.outlined.Inventory
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Lan
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.LocalOffer
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.LowPriority
import androidx.compose.material.icons.outlined.Mail
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Merge
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material.icons.outlined.Newspaper
import androidx.compose.material.icons.outlined.NotStarted
import androidx.compose.material.icons.outlined.PendingActions
import androidx.compose.material.icons.outlined.PestControl
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.PrivacyTip
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.PsychologyAlt
import androidx.compose.material.icons.outlined.Publish
import androidx.compose.material.icons.outlined.QueryStats
import androidx.compose.material.icons.outlined.RateReview
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material.icons.outlined.Reviews
import androidx.compose.material.icons.outlined.RocketLaunch
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material.icons.outlined.Router
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.SavedSearch
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Schema
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.SettingsBackupRestore
import androidx.compose.material.icons.outlined.SettingsInputComponent
import androidx.compose.material.icons.outlined.ShoppingCart
import androidx.compose.material.icons.outlined.Shuffle
import androidx.compose.material.icons.outlined.Slideshow
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Source
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Summarize
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Today
import androidx.compose.material.icons.outlined.Topic
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material.icons.outlined.Troubleshoot
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material.icons.outlined.Webhook
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material.icons.outlined.Workspaces
import androidx.compose.ui.graphics.vector.ImageVector
import dev.chungjungsoo.gptmobile.data.preview.PreviewOperation

/**
 * One outline icon for each operation. The compiler rejects an operation without an icon, and the
 * icon library keeps each vector after its first use, so nothing is resolved again while a row updates.
 */
internal fun previewIcon(operation: PreviewOperation): ImageVector = when (operation) {
    PreviewOperation.THINKING -> Icons.Outlined.Psychology
    PreviewOperation.REASONING -> Icons.Outlined.PsychologyAlt
    PreviewOperation.PLANNING -> Icons.Outlined.Route
    PreviewOperation.UNDERSTANDING -> Icons.Outlined.Lightbulb
    PreviewOperation.ANALYZING -> Icons.Outlined.Analytics
    PreviewOperation.EVALUATING -> Icons.Outlined.Balance
    PreviewOperation.COMPARING -> Icons.AutoMirrored.Outlined.CompareArrows
    PreviewOperation.ORGANIZING -> Icons.Outlined.Topic
    PreviewOperation.CLASSIFYING -> Icons.Outlined.Category
    PreviewOperation.FILTERING -> Icons.Outlined.FilterAlt
    PreviewOperation.IDENTIFYING -> Icons.Outlined.CenterFocusStrong
    PreviewOperation.INVESTIGATING -> Icons.Outlined.Troubleshoot
    PreviewOperation.SUMMARIZING -> Icons.Outlined.Summarize
    PreviewOperation.SYNTHESIZING -> Icons.Outlined.Merge
    PreviewOperation.DECIDING -> Icons.AutoMirrored.Outlined.AltRoute
    PreviewOperation.PROBLEM_SOLVING -> Icons.Outlined.Extension
    PreviewOperation.CONTEXT_GATHERING -> Icons.Outlined.Inventory2
    PreviewOperation.CONTEXT_COMPRESSION -> Icons.Outlined.Compress
    PreviewOperation.EVIDENCE_ORGANIZATION -> Icons.AutoMirrored.Outlined.Rule
    PreviewOperation.DEPENDENCY_ANALYSIS -> Icons.Outlined.Hub
    PreviewOperation.WEB_SEARCH -> Icons.Outlined.TravelExplore
    PreviewOperation.WEB_BROWSING -> Icons.Outlined.Language
    PreviewOperation.WEB_READING -> Icons.AutoMirrored.Outlined.ChromeReaderMode
    PreviewOperation.ARTICLE_READING -> Icons.AutoMirrored.Outlined.Article
    PreviewOperation.DOCUMENTATION_READING -> Icons.AutoMirrored.Outlined.MenuBook
    PreviewOperation.ACADEMIC_RESEARCH -> Icons.Outlined.School
    PreviewOperation.NEWS_SEARCH -> Icons.Outlined.Newspaper
    PreviewOperation.SOURCE_COLLECTION -> Icons.Outlined.CollectionsBookmark
    PreviewOperation.SOURCE_INSPECTION -> Icons.Outlined.FindInPage
    PreviewOperation.EVIDENCE_GATHERING -> Icons.Outlined.ContentPasteSearch
    PreviewOperation.SOURCE_VERIFICATION -> Icons.Outlined.Verified
    PreviewOperation.FACT_CHECKING -> Icons.AutoMirrored.Outlined.FactCheck
    PreviewOperation.CITATION_COLLECTION -> Icons.Outlined.FormatQuote
    PreviewOperation.RESULT_FILTERING -> Icons.Outlined.FilterList
    PreviewOperation.RESEARCH_SYNTHESIS -> Icons.AutoMirrored.Outlined.LibraryBooks
    PreviewOperation.PRODUCT_SEARCH -> Icons.Outlined.ShoppingCart
    PreviewOperation.LODGING_SEARCH -> Icons.Outlined.Hotel
    PreviewOperation.PHOTO_SEARCH -> Icons.Outlined.PhotoLibrary
    PreviewOperation.DATA_COMPARISON -> Icons.Outlined.QueryStats
    PreviewOperation.DATABASE_RETRIEVAL -> Icons.Outlined.Storage
    PreviewOperation.FILE_RETRIEVAL -> Icons.Outlined.FileOpen
    PreviewOperation.FOLDER_LISTING -> Icons.Outlined.FolderOpen
    PreviewOperation.FILE_SEARCH -> Icons.Outlined.SavedSearch
    PreviewOperation.INFORMATION_EXTRACTION -> Icons.AutoMirrored.Outlined.PlaylistAddCheck
    PreviewOperation.DOCUMENT_ANALYSIS -> Icons.Outlined.Description
    PreviewOperation.PDF_INSPECTION -> Icons.Outlined.PictureAsPdf
    PreviewOperation.IMAGE_INSPECTION -> Icons.Outlined.ImageSearch
    PreviewOperation.GITHUB_OPERATION -> Icons.Outlined.Webhook
    PreviewOperation.REPOSITORY_INSPECTION -> Icons.Outlined.Source
    PreviewOperation.REPOSITORY_CLONING -> Icons.Outlined.ContentCopy
    PreviewOperation.REPOSITORY_WORKSPACE -> Icons.Outlined.Workspaces
    PreviewOperation.BRANCH_INSPECTION -> Icons.Outlined.AccountTree
    PreviewOperation.BRANCH_CREATION -> Icons.Outlined.ForkRight
    PreviewOperation.COMMIT_INSPECTION -> Icons.Outlined.Commit
    PreviewOperation.COMMIT_CREATION -> Icons.Outlined.AddTask
    PreviewOperation.CHANGE_COMPARISON -> Icons.Outlined.Difference
    PreviewOperation.PULL_REQUEST_INSPECTION -> Icons.AutoMirrored.Outlined.CallMerge
    PreviewOperation.PULL_REQUEST_REVIEWS -> Icons.Outlined.Reviews
    PreviewOperation.PULL_REQUEST_CREATION -> Icons.Outlined.RateReview
    PreviewOperation.ISSUE_INSPECTION -> Icons.Outlined.BugReport
    PreviewOperation.ISSUE_INVENTORY -> Icons.Outlined.Checklist
    PreviewOperation.ISSUE_MANAGEMENT -> Icons.Outlined.AssignmentTurnedIn
    PreviewOperation.CODE_READING -> Icons.Outlined.Code
    PreviewOperation.CODE_SEARCH -> Icons.AutoMirrored.Outlined.ManageSearch
    PreviewOperation.CODE_EDITING -> Icons.Outlined.EditNote
    PreviewOperation.CODE_GENERATION -> Icons.Outlined.DataObject
    PreviewOperation.DEBUGGING -> Icons.Outlined.PestControl
    PreviewOperation.REFACTORING -> Icons.Outlined.AutoFixHigh
    PreviewOperation.DEPENDENCY_INSPECTION -> Icons.Outlined.Widgets
    PreviewOperation.DEPENDENCY_INSTALLATION -> Icons.Outlined.InstallDesktop
    PreviewOperation.BUILD_EXECUTION -> Icons.Outlined.Construction
    PreviewOperation.UNIT_TESTING -> Icons.Outlined.Science
    PreviewOperation.INTEGRATION_TESTING -> Icons.Outlined.IntegrationInstructions
    PreviewOperation.REGRESSION_TESTING -> Icons.Outlined.Replay
    PreviewOperation.BENCHMARKING -> Icons.Outlined.Speed
    PreviewOperation.CI_CHECKS -> Icons.Outlined.DomainVerification
    PreviewOperation.CI_RUNS -> Icons.Outlined.PlayCircle
    PreviewOperation.CI_JOBS -> Icons.AutoMirrored.Outlined.ViewList
    PreviewOperation.CI_LOGS -> Icons.AutoMirrored.Outlined.ReceiptLong
    PreviewOperation.CI_DEFINITIONS -> Icons.Outlined.Schema
    PreviewOperation.CI_DISPATCH -> Icons.Outlined.NotStarted
    PreviewOperation.PACKAGING -> Icons.Outlined.Inventory
    PreviewOperation.SIGNING -> Icons.Outlined.Key
    PreviewOperation.PUBLISHING -> Icons.Outlined.Publish
    PreviewOperation.DEPLOYMENT -> Icons.Outlined.RocketLaunch
    PreviewOperation.RELEASE_INSPECTION -> Icons.Outlined.LocalOffer
    PreviewOperation.RELEASE_CREATION -> Icons.Outlined.NewReleases
    PreviewOperation.SECURITY_AUDIT -> Icons.Outlined.Security
    PreviewOperation.CONFIGURATION_CHANGE -> Icons.Outlined.Tune
    PreviewOperation.TERMINAL_EXECUTION -> Icons.Outlined.Terminal
    PreviewOperation.CODE_EXECUTION -> Icons.Outlined.DeveloperMode
    PreviewOperation.CODING_AGENT -> Icons.Outlined.SmartToy
    PreviewOperation.CODE_GRAPH -> Icons.Outlined.Lan
    PreviewOperation.GATEWAY_CONNECTION -> Icons.Outlined.Router
    PreviewOperation.SERVER_COMMUNICATION -> Icons.Outlined.Dns
    PreviewOperation.NETWORK_REQUEST -> Icons.Outlined.NetworkCheck
    PreviewOperation.LOCAL_MODEL_LOADING -> Icons.Outlined.DownloadForOffline
    PreviewOperation.CLOUD_MODEL_SELECTION -> Icons.Outlined.CloudQueue
    PreviewOperation.MODEL_ROUTING -> Icons.Outlined.Shuffle
    PreviewOperation.GPU_PROCESSING -> Icons.Outlined.DeveloperBoard
    PreviewOperation.CPU_PROCESSING -> Icons.Outlined.SettingsInputComponent
    PreviewOperation.MEMORY_MANAGEMENT -> Icons.Outlined.Memory
    PreviewOperation.STORAGE_OPERATION -> Icons.Outlined.Save
    PreviewOperation.FILE_REMOVAL -> Icons.Outlined.DeleteOutline
    PreviewOperation.CACHE_RETRIEVAL -> Icons.Outlined.Cached
    PreviewOperation.DIAGNOSTICS -> Icons.Outlined.MonitorHeart
    PreviewOperation.ERROR_RECOVERY -> Icons.Outlined.Healing
    PreviewOperation.RETRYING -> Icons.Outlined.Refresh
    PreviewOperation.QUEUE_MANAGEMENT -> Icons.Outlined.LowPriority
    PreviewOperation.JOB_SCHEDULING -> Icons.Outlined.Schedule
    PreviewOperation.PARALLEL_EXECUTION -> Icons.Outlined.Layers
    PreviewOperation.BACKGROUND_EXECUTION -> Icons.Outlined.PendingActions
    PreviewOperation.SYNCHRONIZATION -> Icons.Outlined.Sync
    PreviewOperation.OPTIMIZATION -> Icons.Outlined.Bolt
    PreviewOperation.PRIVACY_PROTECTION -> Icons.Outlined.PrivacyTip
    PreviewOperation.ACCESS_CHECK -> Icons.Outlined.LockOpen
    PreviewOperation.CONNECTION_RESTORATION -> Icons.Outlined.SettingsBackupRestore
    PreviewOperation.RUNTIME_INSPECTION -> Icons.Outlined.Dashboard
    PreviewOperation.PROVIDER_WAIT -> Icons.Outlined.HourglassEmpty
    PreviewOperation.TOOL_WAIT -> Icons.Outlined.HourglassBottom
    PreviewOperation.USER_DECISION -> Icons.Outlined.TouchApp
    PreviewOperation.TOOL_DISCOVERY -> Icons.Outlined.Handyman
    PreviewOperation.TOOL_USE -> Icons.Outlined.Build
    PreviewOperation.MEMORY_RECALL -> Icons.Outlined.History
    PreviewOperation.MEMORY_CAPTURE -> Icons.Outlined.BookmarkAdd
    PreviewOperation.MODEL_CONSULTATION -> Icons.Outlined.Forum
    PreviewOperation.MODEL_COMPARISON -> Icons.Outlined.Groups
    PreviewOperation.LOCATION_LOOKUP -> Icons.Outlined.LocationOn
    PreviewOperation.PLACE_SEARCH -> Icons.Outlined.Map
    PreviewOperation.ROUTE_PLANNING -> Icons.Outlined.Directions
    PreviewOperation.WEATHER_CHECK -> Icons.Outlined.WbSunny
    PreviewOperation.TIME_CHECK -> Icons.Outlined.Today
    PreviewOperation.CALENDAR_ACCESS -> Icons.Outlined.Event
    PreviewOperation.CONTACT_LOOKUP -> Icons.Outlined.Contacts
    PreviewOperation.MESSAGE_ACCESS -> Icons.Outlined.Mail
    PreviewOperation.WRITING -> Icons.Outlined.Create
    PreviewOperation.EDITING -> Icons.Outlined.Edit
    PreviewOperation.REWRITING -> Icons.Outlined.DriveFileRenameOutline
    PreviewOperation.TRANSLATING -> Icons.Outlined.Translate
    PreviewOperation.DOCUMENT_GENERATION -> Icons.AutoMirrored.Outlined.NoteAdd
    PreviewOperation.SPREADSHEET_GENERATION -> Icons.Outlined.GridOn
    PreviewOperation.PRESENTATION_GENERATION -> Icons.Outlined.Slideshow
    PreviewOperation.CHART_GENERATION -> Icons.Outlined.BarChart
    PreviewOperation.TABLE_GENERATION -> Icons.Outlined.TableChart
    PreviewOperation.IMAGE_GENERATION -> Icons.Outlined.Image
    PreviewOperation.AUDIO_GENERATION -> Icons.Outlined.Audiotrack
    PreviewOperation.SPEECH_PROCESSING -> Icons.Outlined.RecordVoiceOver
    PreviewOperation.FORMATTING -> Icons.AutoMirrored.Outlined.FormatAlignLeft
    PreviewOperation.DATA_VISUALIZATION -> Icons.Outlined.Insights
    PreviewOperation.CALCULATION -> Icons.Outlined.Calculate
    PreviewOperation.FINAL_ANSWER -> Icons.Outlined.TaskAlt
}
