package com.smartdashcam
import android.Manifest
import android.content.Intent
import android.content.ContentValues
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.widget.*
import android.view.WindowInsets
import android.view.View
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import java.util.concurrent.Executors
import androidx.camera.core.ExperimentalGetImage
import android.graphics.*
import android.content.Context
import androidx.camera.view.transform.ImageProxyTransformFactory
import androidx.camera.view.transform.CoordinateTransform
import androidx.camera.view.TransformExperimental

import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.*
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {
 private lateinit var preview: PreviewView
 private lateinit var overlay: DetectionOverlay
 private lateinit var vision: TextView
 private val worker=Executors.newSingleThreadExecutor()
 private val detector by lazy { ObjectDetection.getClient(ObjectDetectorOptions.Builder().setDetectorMode(ObjectDetectorOptions.STREAM_MODE).enableMultipleObjects().enableClassification().build()) }
 private var lastFrame=0L
 private var closing=false

 private lateinit var status: TextView
 private lateinit var record: Button
 private var capture: VideoCapture<Recorder>? = null
 private var recording: Recording? = null
 private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { if(it) startCamera() else status.text="Camera permission required" }
 override fun onCreate(savedInstanceState: Bundle?) {
 super.onCreate(savedInstanceState)
 val root=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(16,12,16,12) }
 status=TextView(this).apply { text="SMART DASHCAM • AI VISION LAB"; textSize=18f }
 root.addView(status)
 preview=PreviewView(this)
 overlay=DetectionOverlay(this)
 val cameraFrame=FrameLayout(this).apply { addView(preview,FrameLayout.LayoutParams(-1,-1)); addView(overlay,FrameLayout.LayoutParams(-1,-1)) }
 root.addView(cameraFrame, LinearLayout.LayoutParams(-1,0,1f))
 vision=TextView(this).apply { text="Experimental object detection • not a driving aid"; textSize=14f }
 root.addView(vision)

 record=Button(this).apply { text="Start recording"; isEnabled=false; setOnClickListener { toggleRecording() } }
 root.addView(record)
 root.addView(Button(this).apply { text="Open Google Maps"; setOnClickListener { launch("geo:0,0") } })
 root.addView(Button(this).apply { text="Open Waze"; setOnClickListener { launch("https://waze.com/ul") } })
 setContentView(root)
 root.setOnApplyWindowInsetsListener { v, ins ->
 val bars=ins.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
 v.setPadding(16+bars.left,12+bars.top,16+bars.right,12+bars.bottom); ins
 }
 root.requestApplyInsets()

 if(ContextCompat.checkSelfPermission(this,Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED) startCamera() else permission.launch(Manifest.permission.CAMERA)
 }
 private fun launch(uri:String) { if(recording!=null){status.text="Stop recording before opening navigation";return}; try { startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(uri))) } catch(e:Exception){status.text="Navigation app unavailable"} }
 @OptIn(ExperimentalGetImage::class, TransformExperimental::class)
 private fun startCamera(){
 val future=ProcessCameraProvider.getInstance(this)
 future.addListener({
 try {
 val provider=future.get()
 val p=Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
 val recorder=Recorder.Builder().setQualitySelector(QualitySelector.from(Quality.HD)).build()
 val video=VideoCapture.withOutput(recorder)
 provider.unbindAll()
 val analysis=ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
 analysis.setAnalyzer(worker) { frame ->
 val now=android.os.SystemClock.elapsedRealtime()
 val media=frame.image
 if(closing || media==null || now-lastFrame<180){frame.close();return@setAnalyzer}
 lastFrame=now
 val source=ImageProxyTransformFactory().apply { isUsingRotationDegrees=true; isUsingCropRect=true }.getOutputTransform(frame)
 try {
 detector.process(InputImage.fromMediaImage(media,frame.imageInfo.rotationDegrees))
 .addOnSuccessListener { objects ->
 if(!closing){
 val target=preview.outputTransform
 val boxes=if(target==null) emptyList() else objects.map { obj ->
 val rect=RectF(obj.boundingBox)
 CoordinateTransform(source,target).mapRect(rect)
 rect to (obj.labels.maxByOrNull { it.confidence }?.text ?: "Object")
 }
 overlay.boxes=boxes; overlay.invalidate()
 vision.text="Objects: "+objects.size+" • experimental, no distance or brake alerts"
 }
 }.addOnFailureListener { if(!closing){vision.text="AI detection unavailable";overlay.boxes=emptyList();overlay.invalidate()} }
 .addOnCompleteListener { frame.close() }
 } catch(e:Exception){frame.close()}
 }
 val group=UseCaseGroup.Builder().addUseCase(p).addUseCase(video).addUseCase(analysis)
 preview.viewPort?.let { group.setViewPort(it) }
 provider.bindToLifecycle(this,CameraSelector.DEFAULT_BACK_CAMERA,group.build())

 capture=video; record.isEnabled=true
 } catch(e:Exception){status.text="Camera unavailable: "+e.message}
 },ContextCompat.getMainExecutor(this))
 }
 private fun toggleRecording(){
 recording?.let { it.stop(); recording=null; record.isEnabled=false; return }
 val video=capture ?: return
 val values=ContentValues().apply { put(MediaStore.Video.Media.DISPLAY_NAME,"Dashcam_"+System.currentTimeMillis()); put(MediaStore.Video.Media.MIME_TYPE,"video/mp4"); put(MediaStore.Video.Media.RELATIVE_PATH,"Movies/SmartDashcam") }
 val output=MediaStoreOutputOptions.Builder(contentResolver,MediaStore.Video.Media.EXTERNAL_CONTENT_URI).setContentValues(values).build()
 recording=video.output.prepareRecording(this,output).start(ContextCompat.getMainExecutor(this)){ event ->
 when(event){
 is VideoRecordEvent.Start -> { record.text="Stop recording"; status.text="Recording • experimental AI vision" }
 is VideoRecordEvent.Finalize -> { recording=null; record.text="Start recording"; record.isEnabled=true; status.text=if(event.hasError()) "Recording failed" else "Saved to Movies/SmartDashcam" }
 }
 }
 }
 override fun onDestroy(){closing=true; worker.shutdown(); detector.close(); super.onDestroy()}
 override fun onStop(){ recording?.stop(); recording=null; super.onStop() }
}

class DetectionOverlay(context:Context): View(context){
 var boxes:List<Pair<RectF,String>> = emptyList()
 private val pen=Paint(Paint.ANTI_ALIAS_FLAG).apply { color=Color.CYAN; strokeWidth=4f; textSize=30f }
 override fun onDraw(canvas:Canvas){super.onDraw(canvas); for((rect,label) in boxes){pen.style=Paint.Style.STROKE;canvas.drawRect(rect,pen);pen.style=Paint.Style.FILL;canvas.drawText(label,rect.left, (rect.top-8).coerceAtLeast(32f),pen)}}
}
