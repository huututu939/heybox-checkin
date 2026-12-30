package com.heybox.checkin.ui

import androidx.compose.foundation.interaction.MutableInteractionSource

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Size
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.heybox.checkin.data.QrDecoder

/**
 * 扫描旧手机上的迁移二维码。
 *
 * 用系统 Camera2 取预览和 Y 平面，交给现有 ZXing core 解码；不引入相机依赖。
 * 预览态只画取景框（模拟器/走查用），不打开相机。
 */
@Composable
internal fun QrScannerScreen(
    preview: Boolean = false,
    onBack: () -> Unit,
    onScanned: (String) -> Unit,
    onPickFile: () -> Unit,
) {
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var asked by remember { mutableStateOf(false) }
    var torch by remember { mutableStateOf(false) }
    var hasTorch by remember { mutableStateOf(false) }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var decoded by remember { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        asked = true
        granted = ok
    }
    // 去系统设置里把相机权限打开后返回，要立刻重新读权限，否则页面仍停在「被拒绝」。
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        if (!preview &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        ) {
            granted = true
        }
        onPauseOrDispose {}
    }
    LaunchedEffect(Unit) {
        if (!preview && !granted) {
            asked = true
            // 相机权限弹窗会让 Activity 短暂离开前台；「最近任务隐藏」开启时
            // 没有这个标记会直接把任务结束，看起来就像闪退。
            MainActivity.skipHideOnLeave = true
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }
    BackHandler { onBack() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0B0D0E))
            // 状态栏闪避由外层 App 统一处理，这里再加一层会空出双倍顶部留白
            .navigationBarsPadding(),
    ) {
        if (preview) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.linearGradient(
                            listOf(Color(0xFF1B2024), Color(0xFF101315), Color(0xFF171B1E)),
                        ),
                    ),
            )
        } else if (granted) {
            CameraPreview(
                modifier = Modifier.fillMaxSize(),
                torch = torch,
                onDecoded = { text ->
                    if (!decoded) {
                        decoded = true
                        onScanned(text)
                    }
                },
                onTorchAvailable = { hasTorch = it },
                onError = { cameraError = it },
            )
        }
        // 压暗取景画面，保证白色提示和取景框在亮场景下也看得清
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.28f)))

        Column(modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onBack, contentPadding = PaddingValues(0.dp)) {
                Text("← 返回", style = MaterialTheme.typography.bodySmall, color = Color(0xFFC9CED2))
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "扫描迁移码",
                style = MaterialTheme.typography.displayLarge,
                color = Color(0xFFF2F4F5),
                fontSize = 32.sp,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "对准旧手机屏幕上的二维码",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFF9AA1A7),
                fontSize = 11.5.sp,
            )
        }

        Viewfinder(
            modifier = Modifier
                .align(Alignment.Center)
                .offset(y = (-40).dp),
        )
        Text(
            cameraError ?: if (!granted && asked) "需要相机权限才能扫码" else "将二维码放入框内，自动识别",
            style = MaterialTheme.typography.bodySmall,
            color = if (cameraError != null) Color(0xFFE08D6C) else Color(0xFFD6DBDF),
            fontSize = 12.sp,
            modifier = Modifier
                .align(Alignment.Center)
                .offset(y = 170.dp)
                .padding(horizontal = 30.dp),
        )

        if (!granted && !preview) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .offset(y = 70.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(Color(0xFF1C2023))
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    if (asked) "相机权限被拒绝" else "需要相机权限",
                    style = MaterialTheme.typography.titleMedium,
                    color = Color(0xFFF2F4F5),
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "只用于扫描旧手机的迁移码，不会保存或上传画面。",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF9AA1A7),
                    fontSize = 11.5.sp,
                )
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (asked) {
                        ScanButton("去设置", primary = false) {
                            MainActivity.skipHideOnLeave = true
                            openAppSettings(context)
                        }
                    }
                    ScanButton("允许使用相机", primary = true) {
                        MainActivity.skipHideOnLeave = true
                        permissionLauncher.launch(Manifest.permission.CAMERA)
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 40.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (hasTorch || preview) {
                ScanButton(if (torch) "关手电筒" else "手电筒", primary = false) { torch = !torch }
            } else {
                Spacer(Modifier.size(1.dp))
            }
            ScanButton("改用迁移包文件", primary = false, onClick = onPickFile)
        }
    }
}

@Composable
private fun Viewfinder(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(248.dp)) {
        val corner = 34.dp.toPx()
        val stroke = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
        val color = Color(0xFFF2F4F5)
        val w = size.width
        val h = size.height
        drawRoundRect(
            color = Color.White.copy(alpha = 0.045f),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(28.dp.toPx()),
            style = androidx.compose.ui.graphics.drawscope.Fill,
        )
        // 四个圆角框
        listOf(
            Triple(Offset(0f, corner), Offset(0f, 0f), Offset(corner, 0f)),
            Triple(Offset(w - corner, 0f), Offset(w, 0f), Offset(w, corner)),
            Triple(Offset(0f, h - corner), Offset(0f, h), Offset(corner, h)),
            Triple(Offset(w - corner, h), Offset(w, h), Offset(w, h - corner)),
        ).forEach { (a, b, c) ->
            drawLine(color, a, b, stroke.width, StrokeCap.Round)
            drawLine(color, b, c, stroke.width, StrokeCap.Round)
        }
    }
}

@Composable
private fun ScanButton(text: String, primary: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .pressScale(source, pressedScale = 0.94f)
            .clip(RoundedCornerShape(999.dp))
            .background(if (primary) Color(0xFFF2F4F5) else Color.White.copy(alpha = 0.12f))
            .clickable(interactionSource = source, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = if (primary) Color(0xFF15181A) else Color(0xFFF2F4F5),
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun CameraPreview(
    modifier: Modifier,
    torch: Boolean,
    onDecoded: (String) -> Unit,
    onTorchAvailable: (Boolean) -> Unit,
    onError: (String) -> Unit,
) {
    val context = LocalContext.current
    val latestDecoded by rememberUpdatedState(onDecoded)
    val latestTorch by rememberUpdatedState(onTorchAvailable)
    val latestError by rememberUpdatedState(onError)
    var controller by remember { mutableStateOf<QrCameraController?>(null) }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            TextureView(ctx).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                        val created = QrCameraController(
                            context = ctx,
                            textureView = this@apply,
                            onDecoded = { latestDecoded(it) },
                            onTorchAvailable = { latestTorch(it) },
                            onError = { latestError(it) },
                        )
                        controller = created
                        created.open()
                    }

                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {}

                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                        controller?.close()
                        controller = null
                        return true
                    }

                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
                }
            }
        },
    )
    LaunchedEffect(torch) { controller?.setTorch(torch) }
    DisposableEffect(Unit) {
        onDispose {
            controller?.close()
            controller = null
        }
    }
}

private class QrCameraController(
    private val context: Context,
    private val textureView: TextureView,
    private val onDecoded: (String) -> Unit,
    private val onTorchAvailable: (Boolean) -> Unit,
    private val onError: (String) -> Unit,
) {
    private val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
    private val thread = HandlerThread("qr-camera").apply { start() }
    private val handler = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var request: CaptureRequest.Builder? = null
    private var previewSize: Size? = null
    private var sensorOrientation = 0
    private var opening = false
    private var closed = false
    private var torch = false
    private var decoded = false
    private var lastAnalyze = 0L

    fun open() {
        if (closed || opening || camera != null) return
        try {
            openInternal()
        } catch (e: Exception) {
            opening = false
            fail("相机打开失败，请检查相机权限")
        }
    }

    @SuppressLint("MissingPermission")
    private fun openInternal() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            fail("需要相机权限才能扫码")
            return
        }
        val cm = manager ?: run { fail("没有找到相机，请改用迁移包文件"); return }
        val id = runCatching {
            cm.cameraIdList.firstOrNull { candidate ->
                cm.getCameraCharacteristics(candidate).get(CameraCharacteristics.LENS_FACING) ==
                    CameraCharacteristics.LENS_FACING_BACK
            } ?: cm.cameraIdList.firstOrNull()
        }.getOrNull() ?: run { fail("没有找到相机，请改用迁移包文件"); return }
        val characteristics = runCatching { cm.getCameraCharacteristics(id) }.getOrNull()
            ?: run { fail("相机不可用，请改用迁移包文件"); return }
        sensorOrientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
        postMain { onTorchAvailable(characteristics.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true) }
        val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val preview = chooseSize(map?.getOutputSizes(SurfaceTexture::class.java).orEmpty().toList())
            ?: run { fail("相机不支持预览"); return }
        previewSize = preview
        val analysis = chooseSize(map?.getOutputSizes(ImageFormat.YUV_420_888).orEmpty().toList()) ?: preview
        reader = ImageReader.newInstance(analysis.width, analysis.height, ImageFormat.YUV_420_888, 2).apply {
            setOnImageAvailableListener({ r -> analyze(r) }, handler)
        }
        val texture = textureView.surfaceTexture ?: run { fail("相机预览不可用"); return }
        texture.setDefaultBufferSize(preview.width, preview.height)
        val previewSurface = Surface(texture)
        opening = true
        try {
            cm.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(cam: CameraDevice) {
                    opening = false
                    camera = cam
                    if (closed) {
                        runCatching { cam.close() }
                        return
                    }
                    createSession(cam, previewSurface)
                }

                override fun onDisconnected(cam: CameraDevice) {
                    opening = false
                    runCatching { cam.close() }
                    if (camera == cam) camera = null
                }

                override fun onError(cam: CameraDevice, error: Int) {
                    opening = false
                    runCatching { cam.close() }
                    if (camera == cam) camera = null
                    if (!closed) fail("相机打开失败，请检查相机权限")
                }
            }, handler)
        } catch (e: Exception) {
            opening = false
            fail("相机打开失败，请检查相机权限")
        }
    }

    private fun createSession(cam: CameraDevice, previewSurface: Surface) {
        val analysisSurface = reader?.surface ?: return
        try {
            cam.createCaptureSession(
                listOf(previewSurface, analysisSurface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        if (closed) {
                            runCatching { s.close() }
                            return
                        }
                        session = s
                        val builder = cam.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                            addTarget(previewSurface)
                            addTarget(analysisSurface)
                            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                            set(
                                CaptureRequest.FLASH_MODE,
                                if (torch) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF,
                            )
                        }
                        request = builder
                        runCatching { s.setRepeatingRequest(builder.build(), null, handler) }
                        postMain { updateTransform() }
                    }

                    override fun onConfigureFailed(s: CameraCaptureSession) {
                        if (!closed) fail("相机预览失败，请改用迁移包文件")
                    }
                },
                handler,
            )
        } catch (e: Exception) {
            if (!closed) fail("相机预览失败，请改用迁移包文件")
        }
    }

    private fun fail(message: String) {
        postMain { onError(message) }
    }

    private fun postMain(block: () -> Unit) {
        main.post { if (!closed) block() }
    }

    private fun updateTransform() {
        val preview = previewSize ?: return
        val view = textureView
        if (view.width <= 0 || view.height <= 0) return
        val matrix = Matrix()
        val viewRect = RectF(0f, 0f, view.width.toFloat(), view.height.toFloat())
        val bufferRect = RectF(0f, 0f, preview.height.toFloat(), preview.width.toFloat())
        val centerX = viewRect.centerX()
        val centerY = viewRect.centerY()
        bufferRect.offset(centerX - bufferRect.centerX(), centerY - bufferRect.centerY())
        matrix.setRectToRect(viewRect, bufferRect, Matrix.ScaleToFit.FILL)
        val scale = maxOf(view.height.toFloat() / preview.height, view.width.toFloat() / preview.width)
        matrix.postScale(scale, scale, centerX, centerY)
        val rotation = (sensorOrientation - displayDegrees() + 360) % 360
        matrix.postRotate(rotation.toFloat(), centerX, centerY)
        view.setTransform(matrix)
    }

    private fun displayDegrees(): Int = when (textureView.display?.rotation ?: Surface.ROTATION_0) {
        Surface.ROTATION_90 -> 90
        Surface.ROTATION_180 -> 180
        Surface.ROTATION_270 -> 270
        else -> 0
    }

    private fun analyze(imageReader: ImageReader) {
        val image = imageReader.acquireLatestImage() ?: return
        try {
            if (closed || decoded) return
            val now = SystemClock.elapsedRealtime()
            if (now - lastAnalyze < 220) return
            lastAnalyze = now
            val plane = image.planes[0]
            val width = image.width
            val height = image.height
            val buffer = plane.buffer
            buffer.rewind()
            val rowStride = plane.rowStride
            val y = ByteArray(width * height)
            if (rowStride == width) {
                buffer.get(y, 0, minOf(y.size, buffer.remaining()))
            } else {
                val row = ByteArray(rowStride)
                for (r in 0 until height) {
                    if (buffer.remaining() < rowStride) break
                    buffer.get(row, 0, rowStride)
                    System.arraycopy(row, 0, y, r * width, width)
                }
            }
            val rotation = (sensorOrientation - displayDegrees() + 360) % 360
            val text = QrDecoder.decodeLuminance(y, width, height, rotation)
                ?: QrDecoder.decodeLuminance(y, width, height, (360 - rotation) % 360)
                ?: QrDecoder.decodeLuminance(y, width, height, 0)
            if (text != null && !decoded) {
                decoded = true
                postMain { onDecoded(text) }
            }
        } catch (e: Exception) {
            // 单帧解析失败不影响下一帧
        } finally {
            runCatching { image.close() }
        }
    }

    fun setTorch(on: Boolean) {
        torch = on
        val s = session ?: return
        val builder = request ?: return
        builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
        builder.set(
            CaptureRequest.FLASH_MODE,
            if (on) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF,
        )
        runCatching { s.setRepeatingRequest(builder.build(), null, handler) }
    }

    fun close() {
        if (closed) return
        closed = true
        runCatching { session?.close() }
        session = null
        runCatching { camera?.close() }
        camera = null
        runCatching { reader?.close() }
        reader = null
        runCatching { handler.removeCallbacksAndMessages(null) }
        runCatching { thread.quitSafely() }
    }

    private fun chooseSize(sizes: List<Size>): Size? {
        if (sizes.isEmpty()) return null
        return sizes.filter { it.width in 640..1920 && it.height in 480..1080 }
            .maxByOrNull { it.width.toLong() * it.height }
            ?: sizes.minByOrNull { it.width.toLong() * it.height }
    }
}
