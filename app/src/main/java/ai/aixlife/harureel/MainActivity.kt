package ai.aixlife.harureel

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.util.LruCache
import android.util.Size
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.aixlife.harureel.ui.theme.*
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 디버그 빌드 검증 전용: adb 로 `--el now_ms <ms>` 를 주면 "이번 주/달" 기준 시각을 바꾼다(폰 시계는 건드리지 않음). */
var debugNowMs: Long? = null

/** 바로 만들기 기본 곡: 3곡 BPM 실측(곡1 약 89 / 곡2 약 132 / 곡3 약 114) 중 가장 빠른 곡 2 (0부터 센 번호). */
const val QUICK_SONG = 1

enum class Screen { Home, Album, Music, Progress, Done }

@UnstableApi
class AppVm(app: Application) : AndroidViewModel(app) {
    var screen by mutableStateOf(Screen.Home)
    var albums by mutableStateOf<List<Album>>(emptyList())
    var collections by mutableStateOf<List<Album>>(emptyList())
    var loading by mutableStateOf(true)
    var album by mutableStateOf<Album?>(null)
    var durationSec by mutableIntStateOf(30)
    var selected by mutableStateOf<Set<Long>>(emptySet())
    var reasons by mutableStateOf<Map<Long, String>>(emptyMap())
    var groups by mutableStateOf<Map<Long, List<Long>>>(emptyMap())
    var title by mutableStateOf("")
    var suggestion by mutableStateOf<String?>(null)
    var analyzing by mutableStateOf(false)
    var song by mutableIntStateOf(-1)
    var progress by mutableFloatStateOf(0f)
    var result by mutableStateOf<Uri?>(null)
    var error by mutableStateOf<String?>(null)
    var toast by mutableStateOf<String?>(null)
    var caption by mutableStateOf("")
    private var job: ExportJob? = null

    // 앨범·장수별 분석 캐시(앱이 열려 있는 동안 유지)
    private val cache = HashMap<String, Analysis>()
    var quickAlbum by mutableStateOf<Album?>(null)
    var quickReady by mutableStateOf(false)

    private fun countFor(a: Album, sec: Int) = minOf((sec / CUT_SEC).toInt(), a.photos.size)
    private suspend fun analysisFor(a: Album, sec: Int): Analysis {
        val n = countFor(a, sec)
        val key = "${a.id}:$n"
        return cache[key] ?: analyze(getApplication(), a.photos, n).also { cache[key] = it }
    }

    fun loadAlbums() {
        loading = true
        viewModelScope.launch {
            val photos = withContext(Dispatchers.IO) { loadCameraPhotos(getApplication()) }
            albums = withContext(Dispatchers.Default) { groupAlbums(photos) }
            collections = buildCollections(photos, debugNowMs ?: System.currentTimeMillis())
            loading = false
            // 열자마자 가장 최근 앨범(없으면 이번 주/달 모음)을 백그라운드로 분석해 둔다
            val q = albums.firstOrNull() ?: collections.firstOrNull()
            quickAlbum = q
            if (q != null) { analysisFor(q, 30); quickReady = true }
        }
    }

    private fun apply(a: Analysis) {
        selected = a.selected.toSet(); reasons = a.reasons; groups = a.groups; suggestion = a.suggestion
    }

    fun open(a: Album) {
        album = a; selected = emptySet(); reasons = emptyMap(); groups = emptyMap(); suggestion = null
        title = a.name; screen = Screen.Album
    }

    fun bestCuts() {
        val a = album ?: return
        analyzing = true
        viewModelScope.launch { apply(analysisFor(a, durationSec)); analyzing = false }
    }

    fun quickMake() {
        val a = quickAlbum ?: return
        viewModelScope.launch {
            album = a; durationSec = 30; song = QUICK_SONG; title = a.name
            apply(analysisFor(a, 30))
            make()
        }
    }

    fun toggle(p: Photo) {
        if (p.id in selected) selected = selected - p.id
        else { selected = selected + p.id; reasons = reasons + (p.id to "직접 고름") }
    }

    /** 길게 누르면 같은 유사 묶음의 다른 사진으로 바꾼다. */
    fun swap(p: Photo) {
        val g = groups[p.id]
        if (g == null || g.size < 2) { toast = "바꿀 비슷한 사진이 없어요"; return }
        val next = g[(g.indexOf(p.id) + 1) % g.size]
        selected = selected - p.id + next
        reasons = reasons - p.id + (next to "비슷한 ${g.size}장 중 직접 바꿈")
        groups = groups - p.id + (next to g)
    }

    fun make() {
        val a = album ?: return
        val photos = a.photos.filter { it.id in selected }
        val cal = java.util.Calendar.getInstance().apply { timeInMillis = photos.first().takenMs }
        caption = "${title.trim().ifBlank { a.name }} | ${cal[java.util.Calendar.MONTH] + 1}월 ${cal[java.util.Calendar.DAY_OF_MONTH]}일"
        progress = 0f; error = null; result = null
        screen = Screen.Progress
        job = ExportJob(
            getApplication(), photos, title.trim().ifBlank { a.name }, a.rangeLine, SONGS.getOrNull(song)?.first,
            onProgress = { progress = it },
            onDone = { result = it; screen = Screen.Done },
            onError = { error = it },
        ).also { it.start() }
    }

    fun cancel() { job?.cancel(); screen = if (album != null) Screen.Music else Screen.Home }
}

private val thumbCache = object : LruCache<Long, Bitmap>(120) {}

@Composable
fun Thumb(photo: Photo, modifier: Modifier = Modifier, size: Int = 256) {
    val ctx = LocalContext.current
    val bmp by produceState<Bitmap?>(thumbCache.get(photo.id), photo.id) {
        if (value == null) {
            value = withContext(Dispatchers.IO) {
                runCatching { ctx.contentResolver.loadThumbnail(photo.uri, Size(size, size), null) }.getOrNull()
            }?.also { thumbCache.put(photo.id, it) }
        }
    }
    Box(modifier.background(ThumbPlaceholder)) {
        bmp?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}

@UnstableApi
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0 && intent.hasExtra("now_ms")) debugNowMs = intent.getLongExtra("now_ms", 0L)
        setContent {
            HarureelTheme {
                Surface(Modifier.fillMaxSize(), color = BgNavy) { Root() }
            }
        }
    }
}

private val PERMS = arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)

@UnstableApi
@Composable
fun Root(vm: AppVm = viewModel()) {
    val ctx = LocalContext.current
    fun granted() = ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
    var ok by remember { mutableStateOf(granted()) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { ok = granted() }
    LaunchedEffect(Unit) { if (!ok) launcher.launch(PERMS) }
    LaunchedEffect(ok) { if (ok && vm.albums.isEmpty()) vm.loadAlbums() }

    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        if (!ok) {
            Center {
                Text("사진을 읽을 수 있게 허용해 주세요", fontSize = 18.sp)
                Spacer(Modifier.height(16.dp))
                Button(onClick = { launcher.launch(PERMS) }) { Text("사진 허용하기") }
            }
        } else when (vm.screen) {
            Screen.Home -> HomeScreen(vm)
            Screen.Album -> AlbumScreen(vm)
            Screen.Music -> MusicScreen(vm)
            Screen.Progress -> ProgressScreen(vm)
            Screen.Done -> DoneScreen(vm)
        }
    }
}

@Composable
fun Center(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxSize().padding(24.dp), Arrangement.Center, Alignment.CenterHorizontally, content = content)

@Composable
fun TopTitle(text: String, onBack: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) TextButton(onClick = onBack) { Text("< 뒤로") } else Spacer(Modifier.width(12.dp))
        Text(text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun AlbumCard(a: Album, onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth().height(200.dp).clip(RoundedCornerShape(20.dp)).clickable { onClick() }) {
        Thumb(a.cover, Modifier.fillMaxSize(), 512)
        Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Transparent, ScrimEnd))))
        Column(Modifier.align(Alignment.BottomStart).padding(16.dp)) {
            Text(a.name, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text("${if (a.collection) a.rangeLine else a.dateLine} · 사진 ${a.photos.size}장", color = Color.White, fontSize = 14.sp)
        }
    }
}

@UnstableApi
@Composable
fun ColumnScope.HomeScreen(vm: AppVm) {
    TopTitle("하루릴")
    when {
        vm.loading -> Center { CircularProgressIndicator() }
        vm.albums.isEmpty() && vm.collections.isEmpty() ->
            Center { Text("묶을 수 있는 앨범이 아직 없어요\n(카메라 사진 8장 이상, 6시간 이내 연속)", fontSize = 16.sp) }
        else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            vm.quickAlbum?.let { q ->
                item(key = "quick") {
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(BrandBlue)
                            .clickable(enabled = vm.quickReady) { vm.quickMake() }.padding(20.dp),
                    ) {
                        Text("바로 만들기", color = OnBrand, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(4.dp))
                        Text("${q.name} · 30초 · 곡 ${QUICK_SONG + 1}", color = OnBrand, fontSize = 15.sp)
                        Spacer(Modifier.height(4.dp))
                        Text(if (vm.quickReady) "베스트 컷을 이미 골라 뒀어요. 한 번 누르면 시작해요" else "베스트 컷을 고르는 중...", color = OnBrand, fontSize = 13.sp)
                    }
                }
            }
            items(vm.collections, key = { it.id }) { a -> AlbumCard(a) { vm.open(a) } }
            items(vm.albums, key = { it.id }) { a -> AlbumCard(a) { vm.open(a) } }
        }
    }
}

@UnstableApi
@Composable
fun ColumnScope.AlbumScreen(vm: AppVm) {
    val a = vm.album ?: return
    BackHandler { vm.screen = Screen.Home }
    TopTitle(a.name) { vm.screen = Screen.Home }
    Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        listOf(15, 30, 60).forEach { s ->
            FilterChip(selected = vm.durationSec == s, onClick = { vm.durationSec = s }, label = { Text("${s}초") })
        }
        Spacer(Modifier.weight(1f))
        Button(onClick = { vm.bestCuts() }, enabled = !vm.analyzing) { Text(if (vm.analyzing) "고르는 중..." else "베스트 컷 고르기") }
    }
    OutlinedTextField(
        value = vm.title, onValueChange = { vm.title = it.take(30) }, singleLine = true,
        label = { Text("영상 제목") }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    )
    vm.suggestion?.let { sg ->
        if (vm.title != sg) TextButton(onClick = { vm.title = sg }, modifier = Modifier.padding(horizontal = 8.dp)) { Text("제목 제안: $sg (누르면 적용)", fontSize = 13.sp) }
    }
    if (vm.selected.isNotEmpty()) Text("사진을 길게 누르면 비슷한 다른 사진으로 바꿀 수 있어요", fontSize = 12.sp, color = TextSub, modifier = Modifier.padding(horizontal = 16.dp))
    val order = a.photos.filter { it.id in vm.selected }.map { it.id }
    val ctx = LocalContext.current
    LaunchedEffect(vm.toast) { vm.toast?.let { android.widget.Toast.makeText(ctx, it, android.widget.Toast.LENGTH_SHORT).show(); vm.toast = null } }
    LazyVerticalGrid(GridCells.Fixed(3), Modifier.weight(1f).padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        items(a.photos, key = { it.id }) { p ->
            val idx = order.indexOf(p.id)
            Box(Modifier.aspectRatio(1f).combinedClickable(onClick = { vm.toggle(p) }, onLongClick = { vm.swap(p) })) {
                Thumb(p, Modifier.fillMaxSize())
                if (idx >= 0) {
                    Box(Modifier.fillMaxSize().background(BrandBlueSoft))
                    Box(Modifier.padding(6.dp).size(26.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary).align(Alignment.TopEnd), Alignment.Center) {
                        Text("${idx + 1}", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                    vm.reasons[p.id]?.let { r ->
                        Text(r, color = Color.White, fontSize = 10.sp, lineHeight = 12.sp, maxLines = 2,
                            modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Color(0xAA000000)).padding(horizontal = 4.dp, vertical = 2.dp))
                    }
                }
            }
        }
    }
    val sec = vm.selected.size * CUT_SEC
    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("${vm.selected.size}장 · 예상 ${"%d:%02d".format(sec.toInt() / 60, sec.toInt() % 60)}", fontSize = 16.sp)
        Spacer(Modifier.weight(1f))
        Button(onClick = { vm.screen = Screen.Music }, enabled = vm.selected.isNotEmpty()) { Text("다음: 음악") }
    }
}

@UnstableApi
@Composable
fun ColumnScope.MusicScreen(vm: AppVm) {
    BackHandler { vm.screen = Screen.Album }
    TopTitle("음악 고르기") { vm.screen = Screen.Album }
    Column(Modifier.weight(1f).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val names = listOf("음악 없음") + SONGS.map { it.second }
        names.forEachIndexed { i, n ->
            val on = vm.song == i - 1
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .background(if (on) BrandBlueFaint else SurfaceNavy).clickable { vm.song = i - 1 }.padding(18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = on, onClick = { vm.song = i - 1 })
                Text(n, fontSize = 18.sp)
            }
        }
        Text("마지막 1초는 소리와 화면이 함께 사라져요", fontSize = 13.sp, color = TextSub)
    }
    Button(onClick = { vm.make() }, modifier = Modifier.fillMaxWidth().padding(16.dp)) { Text("만들기", fontSize = 18.sp) }
}

@UnstableApi
@Composable
fun ProgressScreen(vm: AppVm) {
    BackHandler { vm.cancel() }
    Center {
        if (vm.error != null) {
            Text(vm.error!!, fontSize = 15.sp)
            Spacer(Modifier.height(16.dp))
            Button(onClick = { vm.screen = Screen.Music }) { Text("돌아가기") }
        } else {
            Text("영상을 만드는 중", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(16.dp))
            LinearProgressIndicator(progress = { vm.progress }, Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            Text("${(vm.progress * 100).toInt()}%")
            Spacer(Modifier.height(16.dp))
            TextButton(onClick = { vm.cancel() }) { Text("취소") }
        }
    }
}

@UnstableApi
@Composable
fun DoneScreen(vm: AppVm) {
    val ctx = LocalContext.current
    BackHandler { vm.screen = Screen.Home }
    Center {
        Text("저장했어요", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text("Movies/하루릴 폴더에 들어 있어요", fontSize = 15.sp)
        Spacer(Modifier.height(20.dp))
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(SurfaceNavy).padding(16.dp)) {
            Text("올릴 때 쓸 문구", fontSize = 13.sp, color = TextSub)
            Spacer(Modifier.height(6.dp))
            Text(vm.caption, fontSize = 17.sp)
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = {
                val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("caption", vm.caption))
                android.widget.Toast.makeText(ctx, "복사했어요", android.widget.Toast.LENGTH_SHORT).show()
            }) { Text("복사") }
        }
        Spacer(Modifier.height(24.dp))
        Button(onClick = {
            val i = Intent(Intent.ACTION_VIEW).setDataAndType(vm.result, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ctx.startActivity(i)
        }) { Text("갤러리에서 보기") }
        TextButton(onClick = { vm.screen = Screen.Home }) { Text("처음으로") }
    }
}
