package de.miga.fitbuzz

import android.Manifest
import android.app.TimePickerDialog
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.Settings
import android.telephony.PhoneNumberUtils
import android.text.format.DateFormat
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // The service stops when Android ends the process. Opening FitBuzz starts it again.
        if (buzzer.enabled) runCatching { CallService.start(this) }
        setContent { FitBuzzTheme { Home() } }
    }
}

@Composable
private fun FitBuzzTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val colors = when {
        Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = colors, content = content)
}

private fun neededPermissions(): Array<String> = buildList {
    add(Manifest.permission.READ_PHONE_STATE)
    if (Build.VERSION.SDK_INT >= 31) add(Manifest.permission.BLUETOOTH_CONNECT)
    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
}.toTypedArray()

@Composable
private fun Home() {
    val context = LocalContext.current
    val buzzer = context.buzzer
    val log by buzzer.log.collectAsStateWithLifecycle()
    val busy by buzzer.busy.collectAsStateWithLifecycle()
    // Changes when the state of the phone can have changed, so the rows below are read again.
    var refresh by remember { mutableIntStateOf(0) }
    var enabled by remember { mutableStateOf(buzzer.enabled) }
    LifecycleResumeEffect(Unit) {
        refresh++
        onPauseOrDispose { }
    }
    val canRun = remember(refresh) { CallService.canRun(context) }
    val bluetoothOn = remember(refresh) { buzzer.bluetoothOn() }
    val air = remember(refresh) { buzzer.airName() }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        refresh++
        if (enabled && CallService.canRun(context)) CallService.start(context)
    }

    var picking by remember { mutableStateOf(false) }
    var apps by remember { mutableStateOf(buzzer.apps) }
    val access = remember(refresh) { AppNotifications.allowed(context) }
    if (picking) {
        AppPicker(apps, onChange = { apps = it; buzzer.apps = it }, onClose = { picking = false })
        return
    }

    // The tab stays selected when the screen turns or a picker opens.
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.safeDrawingPadding().padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineMedium)
            Text(
                stringResource(R.string.tagline),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            var muted by remember { mutableStateOf(buzzer.muted) }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Card(Modifier.weight(1f)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            when {
                                !buzzer.hasBluetoothPermission() -> stringResource(R.string.air_need_permission)
                                !bluetoothOn -> stringResource(R.string.bluetooth_off)
                                air == null -> stringResource(R.string.air_not_paired)
                                else -> stringResource(R.string.air_paired, air)
                            },
                        )
                        if (!canRun) {
                            Text(
                                stringResource(R.string.permissions_needed),
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Button(onClick = { ask.launch(neededPermissions()) }) { Text(stringResource(R.string.allow_permissions)) }
                        }
                    }
                }
                Text(stringResource(R.string.mute), style = MaterialTheme.typography.titleMedium)
                Switch(checked = muted, onCheckedChange = { muted = it; buzzer.muted = it })
            }
            if (muted) {
                Text(
                    stringResource(R.string.mute_on),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            TabRow(selectedTabIndex = tab, containerColor = Color.Transparent) {
                TABS.forEachIndexed { index, title ->
                    Tab(selected = tab == index, onClick = { tab = index }, text = { Text(stringResource(title), maxLines = 1) })
                }
            }

            if (tab == TAB_LOG) {
                val list = rememberLazyListState()
                LaunchedEffect(log.size) { if (log.isNotEmpty()) list.scrollToItem(log.size - 1) }
                LazyColumn(Modifier.fillMaxWidth().weight(1f), state = list) {
                    items(log) { line ->
                        Text(line, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                    }
                }
                OutlinedButton(onClick = { buzzer.clearLog() }, enabled = log.isNotEmpty(), modifier = Modifier.align(Alignment.End)) {
                    Text(stringResource(R.string.clear_log))
                }
            } else Column(
                Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (tab == TAB_CALLS) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.buzz_on_calls), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        Switch(
                            checked = enabled && canRun,
                            onCheckedChange = { on ->
                                enabled = on
                                buzzer.enabled = on
                                if (!on) CallService.stop(context)
                                else if (canRun) CallService.start(context)
                                else ask.launch(neededPermissions())
                            },
                        )
                    }

                    var whatsAppCalls by remember { mutableStateOf(buzzer.whatsAppCalls) }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.whatsapp_calls), style = MaterialTheme.typography.titleMedium)
                            Text(
                                if (whatsAppCalls && !access) stringResource(R.string.whatsapp_need) else stringResource(R.string.whatsapp_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (whatsAppCalls && !access) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = whatsAppCalls, onCheckedChange = { whatsAppCalls = it; buzzer.whatsAppCalls = it })
                    }
                    if (whatsAppCalls && !access) {
                        Button(onClick = {
                            runCatching { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                        }) { Text(stringResource(R.string.allow_access)) }
                    }

                    var callUntilAnswered by remember { mutableStateOf(buzzer.callUntilAnswered) }
                    var callBuzzCount by remember { mutableIntStateOf(buzzer.callBuzzCount) }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.until_answered), style = MaterialTheme.typography.titleMedium)
                            Text(
                                if (callUntilAnswered) stringResource(R.string.until_answered_on)
                                else stringResource(R.string.until_answered_off),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = callUntilAnswered, onCheckedChange = { callUntilAnswered = it; buzzer.callUntilAnswered = it })
                    }
                    if (!callUntilAnswered) {
                        Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.buzz_count), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            OutlinedButton(onClick = { callBuzzCount--; buzzer.callBuzzCount = callBuzzCount }, enabled = callBuzzCount > 1) { Text("−") }
                            Text("$callBuzzCount", Modifier.padding(horizontal = 14.dp), style = MaterialTheme.typography.titleMedium)
                            OutlinedButton(onClick = { callBuzzCount++; buzzer.callBuzzCount = callBuzzCount }, enabled = callBuzzCount < Buzzer.MAX_BUZZ_COUNT) { Text("+") }
                        }
                        Row(Modifier.padding(start = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Button(onClick = { buzzer.test(callBuzzCount) }, enabled = !busy && buzzer.hasBluetoothPermission()) { Text(stringResource(R.string.test_buzz)) }
                            OutlinedButton(onClick = { buzzer.stop() }, enabled = busy) { Text(stringResource(R.string.stop)) }
                        }
                    }

                    var onlyChosen by remember { mutableStateOf(buzzer.onlyChosen) }
                    var contacts by remember { mutableStateOf(buzzer.contacts) }
                    val callLog = remember(refresh) { CallService.canReadNumber(context) }
                    val askCallLog = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh++ }
                    // The system contact list. The user picks one phone number, and Android lets FitBuzz read that entry only.
                    val pick = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                        val uri = result.data?.data ?: return@rememberLauncherForActivityResult
                        val picked = runCatching {
                            context.contentResolver.query(uri, arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER), null, null, null)?.use { c ->
                                if (c.moveToFirst()) Contact(c.getString(0) ?: c.getString(1), c.getString(1)) else null
                            }
                        }.getOrNull() ?: return@rememberLauncherForActivityResult
                        if (contacts.none { PhoneNumberUtils.compare(it.number, picked.number) }) {
                            contacts = contacts + picked
                            buzzer.contacts = contacts
                        }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.only_chosen), style = MaterialTheme.typography.titleMedium)
                            Text(
                                when {
                                    !onlyChosen -> stringResource(R.string.every_call)
                                    !callLog -> stringResource(R.string.need_call_log)
                                    contacts.isEmpty() -> stringResource(R.string.no_contacts)
                                    else -> contacts.joinToString { it.name }
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (onlyChosen && (!callLog || contacts.isEmpty())) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = onlyChosen,
                            onCheckedChange = { on ->
                                onlyChosen = on
                                buzzer.onlyChosen = on
                                if (on && !callLog) askCallLog.launch(Manifest.permission.READ_CALL_LOG)
                            },
                        )
                    }
                    if (onlyChosen) {
                        contacts.forEach { contact ->
                            Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(contact.name)
                                    Text(contact.number, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                TextButton(onClick = { contacts = contacts - contact; buzzer.contacts = contacts }) { Text(stringResource(R.string.remove)) }
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            OutlinedButton(onClick = {
                                runCatching { pick.launch(Intent(Intent.ACTION_PICK, Phone.CONTENT_URI)) }
                            }) { Text(stringResource(R.string.add_contact)) }
                            if (!callLog) Button(onClick = { askCallLog.launch(Manifest.permission.READ_CALL_LOG) }) { Text(stringResource(R.string.allow_call_log)) }
                        }
                    }

                    TextButton(onClick = {
                        runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                    }) { Text(stringResource(R.string.battery_settings)) }
                }
                if (tab == TAB_APPS) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.buzz_on_apps), style = MaterialTheme.typography.titleMedium)
                            Text(
                                when {
                                    apps.isEmpty() -> stringResource(R.string.no_apps)
                                    !access -> stringResource(R.string.apps_no_access, apps.size)
                                    else -> pluralStringResource(R.plurals.apps_chosen, apps.size, apps.size)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (apps.isNotEmpty() && !access) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        OutlinedButton(onClick = { picking = true }) { Text(stringResource(R.string.choose_apps)) }
                    }
                    if (apps.isNotEmpty() && !access) {
                        Button(onClick = {
                            runCatching { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                        }) { Text(stringResource(R.string.allow_access)) }
                    }
                }
                if (tab == TAB_BUZZ) {
                    var buzzCount by remember { mutableIntStateOf(buzzer.buzzCount) }
                    var pattern by remember { mutableStateOf(buzzer.pattern) }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.buzz_count), style = MaterialTheme.typography.titleMedium)
                            Text(
                                stringResource(R.string.buzz_count_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        OutlinedButton(onClick = { buzzCount--; buzzer.buzzCount = buzzCount }, enabled = buzzCount > 1) { Text("−") }
                        Text("$buzzCount", Modifier.padding(horizontal = 14.dp), style = MaterialTheme.typography.titleMedium)
                        OutlinedButton(onClick = { buzzCount++; buzzer.buzzCount = buzzCount }, enabled = buzzCount < Buzzer.MAX_BUZZ_COUNT) { Text("+") }
                    }
                    Text(stringResource(R.string.pattern), style = MaterialTheme.typography.titleMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Pattern.entries.forEach { option ->
                            FilterChip(
                                selected = option == pattern,
                                onClick = { pattern = option; buzzer.pattern = option },
                                label = { Text(stringResource(option.label)) },
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(onClick = { buzzer.test() }, enabled = !busy && buzzer.hasBluetoothPermission()) { Text(stringResource(R.string.test_buzz)) }
                        OutlinedButton(onClick = { buzzer.stop() }, enabled = busy) { Text(stringResource(R.string.stop)) }
                    }
                }
                if (tab == TAB_QUIET) {
                    var silentTime by remember { mutableStateOf(buzzer.silentTime) }
                    var silentStart by remember { mutableIntStateOf(buzzer.silentStart) }
                    var silentEnd by remember { mutableIntStateOf(buzzer.silentEnd) }
                    fun clock(minutes: Int) = String.format(Locale.ROOT, "%02d:%02d", minutes / 60, minutes % 60)
                    fun pickTime(minutes: Int, set: (Int) -> Unit) = TimePickerDialog(
                        context, { _, hour, minute -> set(hour * 60 + minute) }, minutes / 60, minutes % 60, DateFormat.is24HourFormat(context),
                    ).show()
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.silent_between), style = MaterialTheme.typography.titleMedium)
                            Text(
                                stringResource(R.string.silent_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = silentTime, onCheckedChange = { silentTime = it; buzzer.silentTime = it })
                    }
                    if (silentTime) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            OutlinedButton(onClick = { pickTime(silentStart) { silentStart = it; buzzer.silentStart = it } }) { Text(clock(silentStart)) }
                            Text(stringResource(R.string.time_to))
                            OutlinedButton(onClick = { pickTime(silentEnd) { silentEnd = it; buzzer.silentEnd = it } }) { Text(clock(silentEnd)) }
                            if (silentEnd <= silentStart) Text(stringResource(R.string.next_day), style = MaterialTheme.typography.bodySmall)
                        }
                        var silentVip by remember { mutableStateOf(buzzer.silentVip) }
                        // The star is in the contact list (Contacts), and Android gives the number of a caller with Call logs.
                        val vipAllowed = remember(refresh) { CallService.canReadContacts(context) && CallService.canReadNumber(context) }
                        val askVip = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh++ }
                        val vipPermissions = arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALL_LOG)
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(stringResource(R.string.vip), style = MaterialTheme.typography.titleMedium)
                                Text(
                                    if (silentVip && !vipAllowed) stringResource(R.string.vip_need)
                                    else stringResource(R.string.vip_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (silentVip && !vipAllowed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = silentVip,
                                onCheckedChange = { on ->
                                    silentVip = on
                                    buzzer.silentVip = on
                                    if (on && !vipAllowed) askVip.launch(vipPermissions)
                                },
                            )
                        }
                        if (silentVip && !vipAllowed) Button(onClick = { askVip.launch(vipPermissions) }) { Text(stringResource(R.string.allow_permissions)) }
                        HorizontalDivider()
                    }

                    var quietInUse by remember { mutableStateOf(buzzer.quietInUse) }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.in_use), style = MaterialTheme.typography.titleMedium)
                            Text(
                                stringResource(R.string.in_use_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = quietInUse, onCheckedChange = { quietInUse = it; buzzer.quietInUse = it })
                    }

                    var waitSeconds by remember { mutableIntStateOf(buzzer.waitSeconds) }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.wait), style = MaterialTheme.typography.titleMedium)
                            Text(
                                stringResource(R.string.wait_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        OutlinedButton(onClick = { waitSeconds--; buzzer.waitSeconds = waitSeconds }, enabled = waitSeconds > 0) { Text("−") }
                        Text(
                            if (waitSeconds == 0) stringResource(R.string.off) else stringResource(R.string.seconds, waitSeconds),
                            Modifier.padding(horizontal = 14.dp),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        OutlinedButton(onClick = { waitSeconds++; buzzer.waitSeconds = waitSeconds }, enabled = waitSeconds < Buzzer.MAX_WAIT_SECONDS) { Text("+") }
                    }

                    var quietInCar by remember { mutableStateOf(buzzer.quietInCar) }
                    val inCar by buzzer.inCar.collectAsStateWithLifecycle()
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.in_car), style = MaterialTheme.typography.titleMedium)
                            Text(
                                stringResource(R.string.in_car_hint) + if (inCar) " " + stringResource(R.string.in_car_now) else "",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = quietInCar, onCheckedChange = { quietInCar = it; buzzer.quietInCar = it })
                    }
                }
            }
        }
    }
}

private val TABS = listOf(R.string.tab_calls, R.string.tab_apps, R.string.tab_buzz, R.string.tab_quiet, R.string.tab_log)
private const val TAB_CALLS = 0
private const val TAB_APPS = 1
private const val TAB_BUZZ = 2
private const val TAB_QUIET = 3
private const val TAB_LOG = 4

private class AppEntry(val pkg: String, val label: String)

/** The launcher apps of the phone with a checkbox each. The chosen apps come first. */
@Composable
private fun AppPicker(chosen: Set<String>, onChange: (Set<String>) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    var all by remember { mutableStateOf<List<AppEntry>?>(null) }
    var query by remember { mutableStateOf("") }
    // The order is set once, when the list opens, so a row does not jump when you tick it.
    val first = remember { chosen }
    BackHandler(onBack = onClose)
    LaunchedEffect(Unit) {
        all = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            pm.queryIntentActivities(launcher, 0)
                .map { it.activityInfo.packageName }
                .distinct()
                .filter { it != context.packageName }
                .map { pkg -> AppEntry(pkg, runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)) }
                .sortedWith(compareBy({ it.pkg !in first }, { it.label.lowercase() }))
        }
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.safeDrawingPadding().padding(horizontal = 20.dp, vertical = 12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.picker_title), Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                Button(onClick = onClose) { Text(stringResource(R.string.done)) }
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                singleLine = true,
                label = { Text(stringResource(R.string.search)) },
            )
            val list = all
            if (list == null) {
                Text(stringResource(R.string.loading_apps))
            } else {
                val shown = list.filter { query.isBlank() || it.label.contains(query.trim(), ignoreCase = true) }
                LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                    items(shown, key = { it.pkg }) { app ->
                        val on = app.pkg in chosen
                        Row(
                            Modifier.fillMaxWidth().clickable { onChange(if (on) chosen - app.pkg else chosen + app.pkg) },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = on, onCheckedChange = null, modifier = Modifier.padding(12.dp))
                            Text(app.label)
                        }
                    }
                }
            }
        }
    }
}
