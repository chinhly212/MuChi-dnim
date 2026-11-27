package com.muchi.admin

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

private val Ink = Color(0xFF18181B)
private val Muted = Color(0xFF71717A)
private val SurfaceBg = Color(0xFFF7F7F8)
private val Gold = Color(0xFFE4B84B)
private val Green = Color(0xFF15803D)
private val Red = Color(0xFFDC2626)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val api = AdminApi(this)
        setContent { MaterialTheme(colorScheme = lightColorScheme(primary = Ink, background = Color.White, surface = Color.White)) { AdminRoot(api) } }
    }
}

private class AdminApi(context: android.content.Context) {
    private val prefs = context.getSharedPreferences("muchi_admin", 0)
    private val http = OkHttpClient.Builder().callTimeout(35, TimeUnit.SECONDS).build()
    var token: String?
        get() = prefs.getString("access_token", null)
        private set(value) { prefs.edit().putString("access_token", value).apply() }
    fun signOut() { prefs.edit().clear().apply() }

    suspend fun login(email: String, password: String) = withContext(Dispatchers.IO) {
        val body = JSONObject().put("email", email).put("password", password).toString()
        val req = Request.Builder().url(BuildConfig.SUPABASE_URL + "/auth/v1/token?grant_type=password")
            .addHeader("apikey", BuildConfig.SUPABASE_ANON_KEY).addHeader("Content-Type", "application/json")
            .post(body.toRequestBody("application/json".toMediaType())).build()
        val response = http.newCall(req).execute()
        val raw = response.body?.string().orEmpty()
        if (!response.isSuccessful) throw IOException("Đăng nhập thất bại HTTP " + response.code + ": " + runCatching { JSONObject(raw).optString("msg") }.getOrDefault(""))
        val obj = JSONObject(raw)
        token = obj.getString("access_token")
        token!!
    }

    suspend fun sendPasswordRecovery(email: String) = withContext(Dispatchers.IO) {
        val body = JSONObject().put("email", email).toString()
        val req = Request.Builder().url(BuildConfig.SUPABASE_URL + "/auth/v1/recover")
            .addHeader("apikey", BuildConfig.SUPABASE_ANON_KEY)
            .addHeader("Content-Type", "application/json")
            .post(body.toRequestBody("application/json".toMediaType())).build()
        val response = http.newCall(req).execute()
        val raw = response.body?.string().orEmpty()
        if (!response.isSuccessful) {
            val detail = runCatching { JSONObject(raw).optString("msg").ifBlank { JSONObject(raw).optString("message") } }.getOrDefault("")
            throw IOException("Không gửi được email khôi phục (HTTP " + response.code + "). " + detail)
        }
    }

    suspend fun call(action: String, values: JSONObject = JSONObject()) = withContext(Dispatchers.IO) {
        val access = token ?: throw IOException("Phiên đăng nhập đã hết hạn")
        values.put("action", action)
        val req = Request.Builder().url(BuildConfig.SUPABASE_URL + "/functions/v1/" + BuildConfig.ADMIN_FUNCTION)
            .addHeader("apikey", BuildConfig.SUPABASE_ANON_KEY).addHeader("Authorization", "Bearer " + access)
            .addHeader("Content-Type", "application/json")
            .post(values.toString().toRequestBody("application/json".toMediaType())).build()
        val response = http.newCall(req).execute()
        val raw = response.body?.string().orEmpty()
        val obj = runCatching { JSONObject(raw) }.getOrElse { JSONObject() }
        if (!response.isSuccessful) throw IOException(when (response.code) {
            401 -> "Phiên đăng nhập hết hạn. Đăng nhập lại."
            403 -> "Tài khoản chưa được cấp quyền Admin."
            else -> obj.optString("error", "Lỗi máy chủ HTTP " + response.code)
        })
        obj
    }
}

private data class UserRow(
    val userId: String, val accountId: String, val name: String, val nickname: String, val avatar: String?,
    val plan: String, val expires: String?, val permanent: Boolean, val status: String,
    val reason: String, val daily: Int, val email: String
)
private data class ErrorRow(val id: Long, val account: String, val userId: String, val code: String, val message: String, val time: String)
private data class TicketRow(val id: String, val account: String, val subject: String, val message: String, val status: String, val time: String)
private data class TxRow(val id: String, val account: String, val provider: String, val amount: Long, val status: String, val time: String)

private fun JSONObject.toUser() = UserRow(
    optString("user_id"), optString("account_id"), optString("display_name"), optString("nickname"),
    optString("avatar_url").takeIf { it.isNotBlank() && it != "null" }, optString("plan", "free"),
    optString("pro_expires_at").takeIf { it.isNotBlank() && it != "null" }, optBoolean("pro_permanent"),
    optString("status", "active"), optString("ban_reason"), optInt("daily_used"), optString("email")
)
private fun JSONObject.toLogs(): List<ErrorRow> {
    val a = optJSONArray("errorLogs") ?: JSONArray()
    return (0 until a.length()).map { i ->
        val o = a.getJSONObject(i); val p = o.optJSONObject("profile")
        ErrorRow(o.optLong("id"), p?.optString("account_id") ?: o.optString("account_id"),
            o.optString("user_id"), o.optString("error_code").ifBlank { "HTTP " + o.optInt("http_status") },
            o.optString("message"), o.optString("created_at"))
    }
}
private fun JSONObject.toUsers(): List<UserRow> {
    val a = optJSONArray("users") ?: JSONArray()
    return (0 until a.length()).map { a.getJSONObject(it).toUser() }
}
private fun JSONObject.toTickets(): List<TicketRow> {
    val a = optJSONArray("tickets") ?: JSONArray()
    return (0 until a.length()).map {
        val o = a.getJSONObject(it); val p = o.optJSONObject("profile")
        TicketRow(o.optString("id"), p?.optString("account_id") ?: o.optString("account_id"),
            o.optString("subject"), o.optString("message"), o.optString("status"), o.optString("created_at"))
    }
}
private fun JSONObject.toTransactions(): List<TxRow> {
    val a = optJSONArray("transactions") ?: JSONArray()
    return (0 until a.length()).map {
        val o = a.getJSONObject(it); val p = o.optJSONObject("profile")
        TxRow(o.optString("id"), p?.optString("account_id") ?: o.optString("account_id"),
            o.optString("provider"), o.optLong("amount"), o.optString("status"), o.optString("created_at"))
    }
}

@Composable
private fun AdminRoot(api: AdminApi) {
    var logged by remember { mutableStateOf(api.token != null) }
    var tab by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var recoveryMessage by remember { mutableStateOf("") }
    var videos by remember { mutableIntStateOf(0) }
    var successToday by remember { mutableIntStateOf(0) }
    var successAll by remember { mutableIntStateOf(0) }
    var logs by remember { mutableStateOf(emptyList<ErrorRow>()) }
    var users by remember { mutableStateOf(emptyList<UserRow>()) }
    var tickets by remember { mutableStateOf(emptyList<TicketRow>()) }
    var transactions by remember { mutableStateOf(emptyList<TxRow>()) }
    var query by remember { mutableStateOf("") }
    var chosenUser by remember { mutableStateOf<UserRow?>(null) }
    var chosenTicket by remember { mutableStateOf<TicketRow?>(null) }
    var supportTab by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()

    fun task(block: suspend () -> Unit) {
        scope.launch {
            busy = true
            try { block(); error = "" } catch (e: Exception) { error = e.message ?: "Có lỗi xảy ra" }
            busy = false
        }
    }
    fun refreshDashboard() = task {
        val o = api.call("dashboard")
        videos = o.optInt("totalVideos"); successToday = o.optInt("successfulTransactionsToday"); successAll = o.optInt("totalSuccessfulTransactions"); logs = o.toLogs()
    }
    fun refreshUsers(term: String = query) = task { users = api.call("users", JSONObject().put("query", term)).toUsers() }
    fun refreshSupport() = task { tickets = api.call("tickets").toTickets(); transactions = api.call("transactions").toTransactions() }

    if (!logged) {
        LoginPage(busy, error, recoveryMessage, { email, pass ->
            recoveryMessage = ""
            task {
                api.login(email, pass)
                val o = api.call("dashboard")
                videos = o.optInt("totalVideos"); successToday = o.optInt("successfulTransactionsToday"); successAll = o.optInt("totalSuccessfulTransactions"); logs = o.toLogs()
                logged = true
            }
        }, { email ->
            recoveryMessage = ""
            task {
                api.sendPasswordRecovery(email)
                recoveryMessage = "Đã gửi yêu cầu khôi phục đến $email. Hãy kiểm tra Hộp thư đến và Spam để mở liên kết đặt lại mật khẩu."
            }
        })
        return
    }

    LaunchedEffect(logged) {
        if (logged) {
            try {
                val d = api.call("dashboard")
                videos = d.optInt("totalVideos"); successToday = d.optInt("successfulTransactionsToday"); successAll = d.optInt("totalSuccessfulTransactions"); logs = d.toLogs()
                users = api.call("users").toUsers()
                tickets = api.call("tickets").toTickets()
                transactions = api.call("transactions").toTransactions()
            } catch (e: Exception) { error = e.message ?: "Không tải được dữ liệu" }
        }
    }

    Scaffold(
        topBar = {
            Row(Modifier.fillMaxWidth().background(Color.White).padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("MuChi Admin", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text("Bảng điều khiển quản trị", fontSize = 12.sp, color = Muted)
                }
                TextButton(onClick = { api.signOut(); logged = false }) { Text("Đăng xuất") }
            }
        },
        bottomBar = {
            NavigationBar(containerColor = Color.White) {
                listOf("Tổng quan", "Người dùng", "Hỗ trợ").forEachIndexed { i, title ->
                    NavigationBarItem(selected = tab == i, onClick = {
                        tab = i
                        if (i == 0) refreshDashboard()
                        if (i == 1) refreshUsers("")
                        if (i == 2) refreshSupport()
                    }, icon = { Text(listOf("⌂", "◎", "✉")[i], fontSize = 20.sp) }, label = { Text(title, fontSize = 11.sp) })
                }
            }
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).background(SurfaceBg)) {
            if (error.isNotBlank()) Text(error, Modifier.fillMaxWidth().padding(12.dp), color = Red, fontSize = 13.sp)
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Ink)
            when (tab) {
                0 -> DashboardPage(videos, successToday, successAll, logs, { refreshDashboard() }, { id ->
                    task { api.call("delete_error_log", JSONObject().put("id", id)); logs = logs.filterNot { it.id == id } }
                })
                1 -> UsersPage(query, users, { query = it }, { refreshUsers(query) }, { chosenUser = it })
                else -> SupportPage(supportTab, tickets, transactions, { supportTab = it }, { chosenTicket = it }, { refreshSupport() })
            }
        }
    }

    chosenUser?.let { user ->
        UserDialog(user, busy, { chosenUser = null }) { action, extra ->
            task {
                api.call(action, extra.put("userId", user.userId))
                val detailResponse = api.call("user_detail", JSONObject().put("userId", user.userId))
                val detail = detailResponse.optJSONObject("profile")
                if (detail != null) chosenUser = detail.put("email", detailResponse.optString("email")).toUser()
                users = api.call("users", JSONObject().put("query", query)).toUsers()
            }
        }
    }
    chosenTicket?.let { ticket ->
        var reply by remember(ticket.id) { mutableStateOf("") }
        AlertDialog(onDismissRequest = { chosenTicket = null }, title = { Text("Phản hồi hỗ trợ") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(ticket.account + " · " + ticket.subject, fontWeight = FontWeight.SemiBold)
                Text(ticket.message, color = Muted)
                OutlinedTextField(reply, { reply = it }, label = { Text("Nội dung phản hồi") }, minLines = 3)
            } },
            confirmButton = { Button(enabled = reply.isNotBlank() && !busy, onClick = {
                task { api.call("reply_ticket", JSONObject().put("id", ticket.id).put("reply", reply)); tickets = api.call("tickets").toTickets(); chosenTicket = null }
            }) { Text("Gửi phản hồi") } },
            dismissButton = { TextButton(onClick = { chosenTicket = null }) { Text("Đóng") } })
    }
}

@Composable
private fun LoginPage(
    busy: Boolean,
    error: String,
    recoveryMessage: String,
    submit: (String, String) -> Unit,
    recover: (String) -> Unit
) {
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    Box(Modifier.fillMaxSize().background(SurfaceBg), contentAlignment = Alignment.Center) {
        Card(Modifier.fillMaxWidth().padding(22.dp)) {
            Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(13.dp)) {
                Text("MuChi Admin", fontSize = 26.sp, fontWeight = FontWeight.Bold)
                Text("Đăng nhập tài khoản quản trị", color = Muted, fontSize = 13.sp)
                OutlinedTextField(email, { email = it; }, Modifier.fillMaxWidth(), label = { Text("Email") }, singleLine = true, enabled = !busy)
                OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), label = { Text("Mật khẩu") }, singleLine = true, enabled = !busy)
                if (error.isNotBlank()) Text(error, color = Red, fontSize = 13.sp)
                if (recoveryMessage.isNotBlank()) Text(recoveryMessage, color = Green, fontSize = 12.sp)
                Button(onClick = { submit(email.trim(), password) }, Modifier.fillMaxWidth(), enabled = !busy && email.contains("@") && password.isNotBlank()) {
                    Text(if (busy) "Đang xử lý…" else "Đăng nhập")
                }
                TextButton(
                    onClick = { recover(email.trim()) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy && email.contains("@")
                ) {
                    Text("Quên mật khẩu? Gửi email khôi phục")
                }
                Text("Nhập đúng email tài khoản đã đăng ký. Nếu không thấy thư, hãy kiểm tra Spam.", color = Muted, fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun DashboardPage(videos: Int, today: Int, allSuccess: Int, logs: List<ErrorRow>, refresh: () -> Unit, delete: (Long) -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(15.dp), verticalArrangement = Arrangement.spacedBy(11.dp)) {
        item { Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Tổng quan hệ thống", Modifier.weight(1f), fontSize = 18.sp, fontWeight = FontWeight.Bold)
            TextButton(onClick = refresh) { Text("Làm mới") }
        } }
        item { Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            StatCard("Tổng video", videos.toString(), Modifier.weight(1f))
            StatCard("Tổng giao dịch thành công", allSuccess.toString(), Modifier.weight(1f))
        } }
        item { StatCard("Giao dịch thành công hôm nay", today.toString(), Modifier.fillMaxWidth()) }
        item { Text("Báo lỗi hệ thống", fontSize = 17.sp, fontWeight = FontWeight.Bold) }
        if (logs.isEmpty()) item { Empty("Chưa có log lỗi.") }
        items(logs, key = { it.id }) { log ->
            Card {
                Column(Modifier.fillMaxWidth().padding(13.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(log.code, color = Red, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        TextButton(onClick = { delete(log.id) }) { Text("Xóa log", color = Red) }
                    }
                    Text("Người dùng: " + log.account.ifBlank { log.userId }, fontSize = 13.sp)
                    Text(log.message, color = Muted, fontSize = 13.sp)
                    Text(log.time, color = Muted, fontSize = 10.sp)
                }
            }
        }
    }
}
@Composable
private fun StatCard(label: String, value: String, modifier: Modifier = Modifier) {
    Card(modifier) { Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text(label, color = Muted, fontSize = 12.sp); Text(value, fontSize = 26.sp, fontWeight = FontWeight.Bold)
    } }
}

@Composable
private fun UsersPage(query: String, users: List<UserRow>, change: (String) -> Unit, search: () -> Unit, select: (UserRow) -> Unit) {
    Column(Modifier.fillMaxSize().padding(14.dp)) {
        Text("Quản lý người dùng", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(query, change, Modifier.weight(1f), singleLine = true, label = { Text("ID / 6 số cuối / tên / biệt danh / email") })
            Spacer(Modifier.width(6.dp)); Button(onClick = search) { Text("Tìm") }
        }
        Spacer(Modifier.height(9.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(users, key = { it.userId }) { u ->
                Card(onClick = { select(u) }) {
                    Row(Modifier.fillMaxWidth().padding(11.dp), verticalAlignment = Alignment.CenterVertically) {
                        Avatar(u.avatar, u.name)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(u.name.ifBlank { "Chưa đặt tên" }, fontWeight = FontWeight.SemiBold)
                            Text(u.nickname.ifBlank { u.email }, color = Muted, fontSize = 12.sp)
                            Text(u.accountId, color = Muted, fontSize = 11.sp)
                        }
                        Status(u.status, u.plan)
                    }
                }
            }
            if (users.isEmpty()) item { Empty("Không tìm thấy người dùng.") }
        }
    }
}
@Composable
private fun Avatar(url: String?, name: String) {
    if (!url.isNullOrBlank()) AsyncImage(url, "Avatar", Modifier.size(46.dp).clip(CircleShape))
    else Box(Modifier.size(46.dp).clip(CircleShape).background(Color(0xFFE4E4E7)), contentAlignment = Alignment.Center) {
        Text(name.firstOrNull()?.uppercase() ?: "?")
    }
}
@Composable
private fun Status(status: String, plan: String) {
    val color = if (status == "banned") Red else if (plan == "pro") Gold else Muted
    val label = if (status == "banned") "BANNED" else plan.uppercase()
    Surface(color = color.copy(alpha = .15f), shape = CircleShape) { Text(label, Modifier.padding(horizontal = 9.dp, vertical = 5.dp), color = color, fontSize = 10.sp, fontWeight = FontWeight.Bold) }
}

@Composable
private fun UserDialog(user: UserRow, busy: Boolean, close: () -> Unit, action: (String, JSONObject) -> Unit) {
    var reason by remember(user.userId) { mutableStateOf(user.reason) }
    AlertDialog(onDismissRequest = close, title = { Text("Quản lý tài khoản") },
        text = {
            Column(Modifier.heightIn(max = 550.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Avatar(user.avatar, user.name); Spacer(Modifier.width(9.dp))
                    Column {
                        Text(user.name, fontWeight = FontWeight.Bold); Text(user.nickname, color = Muted, fontSize = 12.sp)
                        Text(user.accountId, color = Muted, fontSize = 11.sp); Text(user.email, color = Muted, fontSize = 11.sp)
                    }
                }
                Divider()
                Text("Gói: " + user.plan.uppercase() + if (user.permanent) " · Vĩnh viễn" else "", fontWeight = FontWeight.SemiBold)
                user.expires?.let { Text("Hết hạn: " + it, color = Muted, fontSize = 11.sp) }
                Text("Cấp / gia hạn Pro", fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(enabled = !busy, onClick = { action("grant_pro", JSONObject().put("days", 30)) }, contentPadding = PaddingValues(horizontal = 10.dp)) { Text("+30 ngày") }
                    Button(enabled = !busy, onClick = { action("grant_pro", JSONObject().put("days", 90)) }, contentPadding = PaddingValues(horizontal = 10.dp)) { Text("+90 ngày") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(enabled = !busy, onClick = { action("grant_pro", JSONObject().put("permanent", true).put("days", JSONObject.NULL)) }) { Text("Vĩnh viễn") }
                    OutlinedButton(enabled = !busy, onClick = { action("downgrade_free", JSONObject()) }) { Text("Hạ Free") }
                }
                Divider()
                Text("Khóa / mở khóa tài khoản", fontWeight = FontWeight.SemiBold)
                OutlinedTextField(reason, { reason = it }, Modifier.fillMaxWidth(), label = { Text("Lý do khóa") }, minLines = 2)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(if (user.status == "banned") "Đang khóa tài khoản" else "Tài khoản đang hoạt động", fontWeight = FontWeight.Medium)
                        Text("Bật để khóa, tắt để mở khóa", color = Muted, fontSize = 11.sp)
                    }
                    Switch(
                        checked = user.status == "banned",
                        onCheckedChange = { checked ->
                            if (checked) action("set_ban", JSONObject().put("banned", true).put("reason", reason))
                            else action("set_ban", JSONObject().put("banned", false))
                        },
                        enabled = !busy && (user.status == "banned" || reason.isNotBlank())
                    )
                }
                Divider()
                Text("Hỗ trợ kỹ thuật", fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    OutlinedButton(enabled = !busy, onClick = { action("reset_daily", JSONObject()) }) { Text("Reset lượt ngày") }
                    OutlinedButton(enabled = !busy, onClick = { action("clear_api_errors", JSONObject()) }) { Text("Xóa lỗi API") }
                }
                Text("Lượt dùng hôm nay: " + user.daily, color = Muted, fontSize = 11.sp)
            }
        }, confirmButton = { TextButton(onClick = close) { Text("Đóng") } })
}

@Composable
private fun SupportPage(tab: Int, tickets: List<TicketRow>, tx: List<TxRow>, change: (Int) -> Unit, openTicket: (TicketRow) -> Unit, refresh: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Hỗ trợ & giao dịch", Modifier.weight(1f), fontSize = 18.sp, fontWeight = FontWeight.Bold)
            TextButton(onClick = refresh) { Text("Làm mới") }
        }
        TabRow(selectedTabIndex = tab) {
            Tab(tab == 0, { change(0) }, text = { Text("Khiếu nại / Hỗ trợ") })
            Tab(tab == 1, { change(1) }, text = { Text("Lịch sử Pro") })
        }
        if (tab == 0) {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(top = 9.dp)) {
                items(tickets, key = { it.id }) { t ->
                    Card(onClick = { openTicket(t) }) {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(t.account + " · " + t.status.uppercase(), fontWeight = FontWeight.SemiBold)
                            Text(t.subject); Text(t.message, color = Muted, fontSize = 12.sp, maxLines = 3)
                            Text(t.time, color = Muted, fontSize = 10.sp)
                        }
                    }
                }
                if (tickets.isEmpty()) item { Empty("Chưa có yêu cầu hỗ trợ.") }
            }
        } else {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(top = 9.dp)) {
                items(tx, key = { it.id }) { t ->
                    Card {
                        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(t.account, fontWeight = FontWeight.SemiBold)
                                Text(t.provider.uppercase() + " · " + t.time, color = Muted, fontSize = 11.sp)
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text("%,d đ".format(t.amount), fontWeight = FontWeight.Bold)
                                Text(t.status.uppercase(), color = if (t.status == "success") Green else Muted, fontSize = 10.sp)
                            }
                        }
                    }
                }
                if (tx.isEmpty()) item { Empty("Chưa có giao dịch. ZaloPay cần ghi giao dịch thành công vào transactions để hiển thị tại đây.") }
            }
        }
    }
}

@Composable
private fun Empty(text: String) {
    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { Text(text, color = Muted, fontSize = 13.sp) }
}
