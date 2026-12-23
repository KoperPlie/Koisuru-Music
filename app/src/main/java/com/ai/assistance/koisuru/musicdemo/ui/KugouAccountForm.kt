package com.ai.assistance.koisuru.musicdemo.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.ai.assistance.koisuru.musicdemo.data.KugouLoginAccount
import com.ai.assistance.koisuru.musicdemo.data.KugouRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun KugouAccountForm(
    repository: KugouRepository,
    passwordLogin: Boolean,
    loading: Boolean,
    onToken: (String) -> Unit,
) {
    key(passwordLogin) {
        val scope = rememberCoroutineScope()
        var username by remember { mutableStateOf("") }
        var secret by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        var sending by remember { mutableStateOf(false) }
        var countdown by remember { mutableIntStateOf(0) }
        var feedback by remember { mutableStateOf<String?>(null) }
        var accounts by remember { mutableStateOf(emptyList<KugouLoginAccount>()) }
        LaunchedEffect(countdown) {
            if (countdown > 0) {
                delay(1000)
                countdown--
            }
        }
        fun login(userId: String? = null) {
            if (busy || sending || loading) return
            busy = true
            feedback = null
            scope.launch {
                try {
                    if (passwordLogin) {
                        val credential = repository.loginWithPassword(username, secret)
                        secret = ""
                        onToken(credential)
                    } else {
                        val result = repository.loginWithPhone(username, secret, userId)
                        accounts = result.accounts
                        result.credential?.let { secret = ""; onToken(it) }
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    feedback = error.message ?: "酷狗登录失败，请稍后重试"
                } finally {
                    busy = false
                }
            }
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Text(if (passwordLogin) "使用酷狗账号登录" else "手机号验证码登录", style = MaterialTheme.typography.headlineSmall, color = MusicInk)
            OutlinedTextField(username, onValueChange = {
                username = if (passwordLogin) it else it.filter(Char::isDigit).take(11)
                accounts = emptyList()
            }, modifier = Modifier.fillMaxWidth(), label = { Text(if (passwordLogin) "酷狗账号 / 手机号" else "手机号") },
                enabled = !busy && !sending && !loading, singleLine = true,
                shape = MusicPillShape, keyboardOptions = KeyboardOptions(keyboardType = if (passwordLogin) KeyboardType.Text else KeyboardType.Phone))
            OutlinedTextField(secret, onValueChange = { secret = it; accounts = emptyList() },
                modifier = Modifier.fillMaxWidth(), label = { Text(if (passwordLogin) "密码" else "验证码") },
                enabled = !busy && !sending && !loading, singleLine = true, shape = MusicPillShape,
                keyboardOptions = KeyboardOptions(keyboardType = if (passwordLogin) KeyboardType.Password else KeyboardType.Number),
                visualTransformation = if (passwordLogin) PasswordVisualTransformation() else VisualTransformation.None,
                trailingIcon = if (passwordLogin) null else ({
                    TextButton(enabled = username.length == 11 && countdown == 0 && !sending && !busy && !loading,
                        onClick = {
                            sending = true
                            feedback = null
                            scope.launch {
                                try {
                                    repository.sendPhoneCode(username)
                                    countdown = 60
                                    feedback = "验证码已发送"
                                } catch (error: CancellationException) { throw error }
                                catch (error: Exception) { feedback = error.message ?: "验证码发送失败" }
                                finally { sending = false }
                            }
                        }) { Text(if (countdown > 0) "${countdown}s" else if (sending) "发送中" else "获取验证码") }
                }))
            if (accounts.isNotEmpty()) {
                Text("请选择该手机号关联的酷狗账号", color = MusicMuted)
                accounts.forEach { account ->
                    Row(Modifier.fillMaxWidth().musicGlass(MusicPillShape).clickable(enabled = !busy && !loading) {
                        login(account.userId)
                    }.padding(14.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        MusicArtwork(account.avatarUrl, Modifier.size(42.dp), corner = 21)
                        Text(account.nickname, color = MusicInk)
                    }
                }
            }
            feedback?.let { Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall) }
            Button(onClick = { login() }, enabled = username.isNotBlank() && secret.isNotBlank() && !busy && !sending && !loading,
                modifier = Modifier.fillMaxWidth()) {
                Text(if (busy || loading) "正在登录…" else "登录并同步")
            }
            Text("登录信息直接提交酷狗官方接口，密码仅用于本次登录。", color = MusicMuted, style = MaterialTheme.typography.bodySmall)
        }
    }
}
