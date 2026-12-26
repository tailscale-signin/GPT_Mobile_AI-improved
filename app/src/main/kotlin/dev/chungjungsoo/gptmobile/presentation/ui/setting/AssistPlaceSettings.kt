package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.workspace.AssistPreferences
import dev.chungjungsoo.gptmobile.presentation.ui.home.AssistCalendar
import dev.chungjungsoo.gptmobile.presentation.ui.home.AssistGreetingPreview
import java.time.LocalDate
import java.time.MonthDay
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.round
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

@Composable
internal fun AssistGreetingSettings(vm: VirtualAssistViewModel, p: AssistPreferences) {
    var name by remember(p.name) { mutableStateOf(p.name) }
    var preview by rememberSaveable { mutableStateOf("Now") }
    val locale = LocalLocale.current.platformLocale
    val calendar = if (p.region.isBlank()) p.copy(region = locale.country) else p
    val occasions = AssistCalendar.occasions(calendar)
    val today = LocalDate.now()
    val sample = when (preview) {
        "Now" -> java.time.LocalDateTime.now()
        "Morning" -> today.atTime(8, 0)
        "Afternoon" -> today.atTime(14, 0)
        "Evening" -> today.atTime(19, 0)
        "Late night" -> today.atTime(1, 0)
        else -> if (preview in occasions) MonthDay.parse("--$preview").atYear(today.year).atTime(10, 0) else today.atTime(12, 0)
    }
    val example = calendar.copy(
        name = name,
        holidays = if (preview == "Now") p.holidays else preview in occasions,
        regional = if (preview == "Now") p.regional else preview in occasions,
        mutedDates = if (preview == "Now") p.mutedDates else emptyList()
    )
    AssistGreetingPreview(example, sample)
    AssistNote("Preview only · Choose a date to try its greeting")
    AssistChoices(listOf("Now", "Morning", "Afternoon", "Evening", "Late night").map { it to it } + occasions.toList(), preview) { preview = it }
    AssistGroup("Welcome") {
        AssistToggle("Personal greeting", "Follow your device clock", p.greeting) { on -> vm.preferences { it.copy(greeting = on) } }
        AssistToggle("Stacked cards on Home", "Turn off to use the skyline and the original highlights layout", p.stackedHome) { on ->
            vm.preferences { it.copy(stackedHome = on) }
        }
        AssistToggle("New Chat welcome", "Show the greeting and editable suggestions in regular chats", p.newChatWelcome, p.greeting) { on ->
            vm.preferences { it.copy(newChatWelcome = on) }
        }
        AssistToggle("Voice chat greeting", "Say hello once when you open voice chat", p.voiceGreeting, p.greeting) { on ->
            vm.preferences { it.copy(voiceGreeting = on) }
        }
        AssistToggle("Holiday greetings", "Christmas and New Year", p.holidays) { on -> vm.preferences { it.copy(holidays = on) } }
        AssistToggle("Important local dates", "Use a regional calendar without GPS", p.regional) { on -> vm.preferences { it.copy(regional = on) } }
    }
    OutlinedTextField(
        name,
        { name = it.take(64) },
        Modifier.fillMaxWidth(),
        label = { Text("Your name · optional") },
        singleLine = true
    )
    if (name != p.name) {
        TextButton(onClick = { vm.preferences { it.copy(name = name.trim()) } }) { Text(if (name.isBlank()) "Remove name" else "Save name") }
    }
    if (p.regional) {
        AssistNote("Calendar region")
        val device = locale.getDisplayCountry(locale)
        val options = listOf("" to if (device.isBlank()) "Device region" else "Device · $device") + AssistCalendar.regions.toList().sortedBy { it.second }
        AssistChoices(options, p.region) { region ->
            vm.preferences { pref -> pref.copy(region = region, mutedDates = pref.mutedDates.filter { it == "12-25" || it == "01-01" }) }
            preview = "Now"
        }
    }
    val dates = occasions.filterKeys { if (it == "12-25" || it == "01-01") p.holidays else p.regional }
    if (dates.isNotEmpty()) {
        AssistGroup("Included dates") {
            dates.forEach { (date, title) ->
                val whenText = MonthDay.parse("--$date").format(DateTimeFormatter.ofPattern("MMMM d", locale))
                AssistToggle(title, whenText, date !in p.mutedDates) { on ->
                    vm.preferences { pref -> pref.copy(mutedDates = if (on) pref.mutedDates - date else pref.mutedDates + date) }
                }
            }
        }
    } else if (p.regional) {
        AssistNote("Choose another calendar to see regional dates.")
    }
}

internal fun validAssistArea(area: String): Boolean {
    val place = area.trim()
    return place.length in 2..100 && place.any(Char::isLetter) && place.all { it.isLetterOrDigit() || it in " ,.'’-()" }
}

@Composable
internal fun AssistAreaField(value: String, change: (String) -> Unit) {
    OutlinedTextField(
        value,
        { change(it.take(100)) },
        Modifier.fillMaxWidth(),
        label = { Text("City or neighbourhood") },
        placeholder = { Text("The Junction, Toronto") },
        singleLine = true,
        isError = value.isNotBlank() && !validAssistArea(value)
    )
    AssistNote("Use only a neighbourhood or city. Leave out your street address.")
}

@Composable
internal fun AssistNearby(vm: VirtualAssistViewModel, p: AssistPreferences) {
    var draft by remember(p.area, p.nearby) { mutableStateOf(p.area) }
    val locationAllowed by vm.locationAllowed.collectAsStateWithLifecycle()
    if (p.nearby) {
        AssistGroup("Your neighbourhood") {
            AssistToggle("Nearby updates", p.area, true) { vm.preferences { it.copy(nearby = false, area = "", deals = false) } }
            AssistToggle("New stores", "Opening announcements", p.stores) { on -> vm.preferences { it.copy(stores = on) } }
            AssistToggle("Local deals", "Check public offers with a closing date", p.deals) { on -> vm.preferences { it.copy(deals = on) } }
        }
    }
    AssistAreaField(draft) { draft = it }
    if (locationAllowed) {
        AssistCitySuggestion(vm) { suggestion -> draft = suggestion }
    } else {
        AssistNote("Device Location is off. You can still enter an area manually.")
    }
    AssistNote("Public searches use the area above. Changing it clears previous local highlights. Store openings start on and deals stay off until you choose them.")
    Button(
        onClick = {
            val confirmed = draft.trim()
            vm.preferences { it.copy(nearby = true, area = confirmed, stores = true, deals = false) }
        },
        enabled = validAssistArea(draft) && (!p.nearby || draft.trim() != p.area),
        modifier = Modifier.fillMaxWidth()
    ) { Text(if (p.nearby) "Confirm area change" else "Allow neighbourhood updates") }
    if (p.nearby) OutlinedButton(onClick = { vm.refreshFeed() }) { Text("Check for updates") }
}

@Composable
private fun AssistCitySuggestion(vm: VirtualAssistViewModel, suggest: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted && vm.locationAllowed.value && !vm.privateMode.value && vm.options.value.enabled) {
            busy = true
            scope.launch {
                try {
                    val place = currentCity(context.applicationContext) { vm.locationAllowed.value && !vm.privateMode.value && vm.options.value.enabled }
                    if (place != null && validAssistArea(place) && !vm.privateMode.value && vm.locationAllowed.value && vm.options.value.enabled) {
                        suggest(place)
                        message = "Review the suggested city above and confirm it before public searches begin."
                    } else {
                        message = "City unavailable. Enter an area manually."
                    }
                } finally {
                    busy = false
                }
            }
        } else {
            message = "Location unavailable. Enter an area manually."
        }
    }
    OutlinedButton(
        onClick = { permission.launch(Manifest.permission.ACCESS_COARSE_LOCATION) },
        enabled = !busy
    ) { Text(if (busy) "Finding your city…" else "Suggest my city once") }
    AssistNote("Android may use its geocoding service for an approximate location. Nexus keeps only the place name you confirm.")
    if (message.isNotBlank()) AssistNote(message)
}

/** One explicit foreground request. Round the fix before geocoding, even if the OS grants precise access. */
private suspend fun currentCity(context: Context, allowed: () -> Boolean): String? = withContext(Dispatchers.IO) {
    try {
        val manager = context.getSystemService(LocationManager::class.java) ?: return@withContext null
        if (!allowed() || !manager.isLocationEnabled || !Geocoder.isPresent()) return@withContext null
        val provider = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.FUSED_PROVIDER).firstOrNull(manager::isProviderEnabled)
            ?: return@withContext null
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) return@withContext null
        val fix = withTimeoutOrNull(10_000L) {
            suspendCancellableCoroutine<Location?> { result ->
                val signal = CancellationSignal()
                result.invokeOnCancellation { signal.cancel() }
                manager.getCurrentLocation(provider, signal, context.mainExecutor) { result.resume(it) }
            }
        } ?: return@withContext null
        currentCoroutineContext().ensureActive()
        if (!allowed() || ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) return@withContext null
        val latitude = round(fix.latitude * 20) / 20
        val longitude = round(fix.longitude * 20) / 20
        val geocoder = Geocoder(context, Locale.getDefault())
        val address = if (Build.VERSION.SDK_INT >= 33) {
            withTimeoutOrNull(8_000L) {
                suspendCancellableCoroutine<Address?> { result ->
                    geocoder.getFromLocation(
                        latitude,
                        longitude,
                        1,
                        object : Geocoder.GeocodeListener {
                            override fun onGeocode(addresses: MutableList<Address>) = result.resume(addresses.firstOrNull())
                            override fun onError(errorMessage: String?) = result.resume(null)
                        }
                    )
                }
            }
        } else {
            @Suppress("DEPRECATION")
            geocoder.getFromLocation(latitude, longitude, 1)?.firstOrNull()
        }
        if (address == null) return@withContext null
        val city = address.locality ?: address.subAdminArea ?: return@withContext null
        listOfNotNull(city, address.adminArea).distinct().joinToString(", ")
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}
