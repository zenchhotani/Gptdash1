package com.smartdashcam
import android.Manifest
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import com.google.mediapipe.framework.image.BitmapImageBuilder
import android.os.PowerManager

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
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.speech.tts.TextToSpeech
import android.view.WindowManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import java.util.Locale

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
 private var roadDetector:ObjectDetector?=null
 private val roadLabels=setOf("car","truck","bus","motorcycle","bicycle","person","traffic light","stop sign")
 private val power by lazy { getSystemService(Context.POWER_SERVICE) as PowerManager }

 @Volatile private var visionEnabled=false
 @Volatile private var sceneEnabled=false
 private var voiceEnabled=false
 private var gpsEnabled=false
 @Volatile private var trackingEnabled=true
 @Volatile private var showConfidence=true
 private data class Track(val id:Int,val kind:String,val rect:RectF,val time:Long)
 private var tracks=emptyList<Track>()
 private var nextId=1
 private var trackGeneration=-1
 private fun trackObjects(objects:List<Pair<RectF,String>>,now:Long,gen:Int):List<Pair<RectF,String>> {
 if(trackGeneration!=gen){tracks=emptyList();trackGeneration=gen}
 val available=tracks.filter{now-it.time<1800}.toMutableList()
 val updated=mutableListOf<Track>()
 val result=objects.map{(rect,label)->
 val kind=label.substringBeforeLast(" ")
 val match=available.filter{it.kind==kind}.maxByOrNull{old->
 val overlap=RectF(old.rect)
 if(!overlap.intersect(rect)) 0f else overlap.width()*overlap.height()/(old.rect.width()*old.rect.height()+rect.width()*rect.height()-overlap.width()*overlap.height()).coerceAtLeast(1f)
 }?.takeIf{old->val overlap=RectF(old.rect);overlap.intersect(rect) && overlap.width()*overlap.height()/(old.rect.width()*old.rect.height()+rect.width()*rect.height()-overlap.width()*overlap.height()).coerceAtLeast(1f)>0.25f}
 if(match!=null)available.remove(match)
 val id=match?.id ?: nextId++
 updated.add(Track(id,kind,RectF(rect),now))
 val caption=if(showConfidence)label else kind
 val motion=if(motionEnabled && match!=null && now-match.time<800 && kind in setOf("car","truck","bus","motorcycle","bicycle")){
 val ratio=rect.width()*rect.height()/(match.rect.width()*match.rect.height()).coerceAtLeast(1f)
 when {ratio>1.25f -> " • growing";ratio<0.8f -> " • shrinking";else -> ""}
 }else ""
 rect to ((if(trackingEnabled) "$caption #$id" else caption)+motion)
 }
 tracks=updated+available
 return result
 }
 private lateinit var signStatus:TextView
 @Volatile private var signalEnabled=false
 private fun signalCandidate(b:Bitmap,rect:RectF):String {
 val r=Rect().also { rect.roundOut(it) }
 val left=r.left.coerceIn(0,b.width-1);val top=r.top.coerceIn(0,b.height-1)
 val right=r.right.coerceIn(left+1,b.width);val bottom=r.bottom.coerceIn(top+1,b.height)
 var red=0;var yellow=0;var green=0
 val hsv=FloatArray(3)
 for(y in top until bottom step 2) for(x in left until right step 2){
 Color.colorToHSV(b.getPixel(x,y),hsv)
 if(hsv[1]<0.55f || hsv[2]<0.65f)continue
 when {hsv[0]<15 || hsv[0]>345 -> red++;hsv[0] in 35f..65f -> yellow++;hsv[0] in 80f..165f -> green++}
 }
 val ranked=listOf("red" to red,"yellow" to yellow,"green" to green).sortedByDescending{it.second}
 return if(ranked[0].second>=8 && ranked[0].second>ranked[1].second*2) ranked[0].first else "unknown"
 }
 private var activeCamera:androidx.camera.core.Camera?=null
 @Volatile private var diagnostic=false
 @Volatile private var threshold=0.55f
 private var requestedZoom=1f
 private var selectedCameraId:String?=null
 private val prefs by lazy {getSharedPreferences("road_settings",Context.MODE_PRIVATE)}
 private fun selectLens(id:String?){
 if(recording!=null || !record.isEnabled){status.text="Stop recording before switching cameras";return}
 selectedCameraId=id;requestedZoom=1f;generation++;overlay.boxes=emptyList();overlay.invalidate();startCamera()
 }
 private fun cameraReport():String {
 val manager=getSystemService(Context.CAMERA_SERVICE) as android.hardware.camera2.CameraManager
 return try {
 val rear=manager.cameraIdList.mapNotNull { id ->
 val c=manager.getCameraCharacteristics(id)
 if(c.get(android.hardware.camera2.CameraCharacteristics.LENS_FACING)!=android.hardware.camera2.CameraCharacteristics.LENS_FACING_BACK) null
 else "Rear "+id+": "+(c.get(android.hardware.camera2.CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.joinToString() ?: "?")+" mm; physical IDs "+c.physicalCameraIds.joinToString()
 }
 val concurrent=if(android.os.Build.VERSION.SDK_INT>=30) manager.concurrentCameraIds.joinToString() else "Unavailable"
 rear.joinToString("\n")+"\nConcurrent logical camera sets: "+concurrent+"\nPhysical lens concurrency is not verified."
 }catch(e:Exception){"Camera capability query unavailable"}
 }
 private var quality=Quality.HD
 @Volatile private var motionEnabled=false
 private var lastFrame=0L
 @Volatile private var generation=0
 private fun settings(){
 val panel=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL;setPadding(24,12,24,12) }
 fun toggle(label:String,initial:Boolean,change:(Boolean)->Unit){
 panel.addView(Switch(this).apply { text=label;isChecked=initial;setOnCheckedChangeListener { _,checked -> prefs.edit().putBoolean(label,checked).apply();change(checked) } })
 }
 toggle("Road object detection",visionEnabled){ visionEnabled=it;generation++;overlay.boxes=emptyList();overlay.invalidate();vision.text=if(it) "Vision starting • not a driving aid" else "AI vision off" }

 panel.addView(Button(this).apply {text="Camera hardware report";setOnClickListener{
 android.app.AlertDialog.Builder(this@MainActivity).setTitle("Camera capabilities").setMessage(cameraReport()).setPositiveButton("Close",null).show()
 }})
 panel.addView(Button(this).apply {text="Main rear camera";setOnClickListener{selectLens(null)}})
 panel.addView(Button(this).apply {text="Ultrawide camera (experimental)";setOnClickListener{selectLens("2")}})
 val zoom=activeCamera?.cameraInfo?.zoomState?.value
 if(zoom!=null){
 val options=listOf(0.5f,1f,3f).filter{it>=zoom.minZoomRatio && it<=zoom.maxZoomRatio}
 options.forEach { ratio -> panel.addView(Button(this).apply {text="Camera zoom "+ratio+"x";setOnClickListener{
 if(recording!=null || !record.isEnabled){status.text="Stop recording before changing zoom";return@setOnClickListener}
 requestedZoom=ratio
 activeCamera?.cameraControl?.setZoomRatio(ratio)
 generation++
 }}) }
 }
 toggle("Experimental signal color candidates",signalEnabled){signalEnabled=it;generation++;signStatus.text="Signs • awaiting detection"}
 toggle("Raw AI frame diagnostic",diagnostic){diagnostic=it;generation++;overlay.debugFrame=null;overlay.invalidate()}
 panel.addView(TextView(this).apply{text="Detection confidence threshold"})
 panel.addView(SeekBar(this).apply{max=40;progress=((threshold-0.35f)*100).toInt().coerceIn(0,40);setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
 override fun onProgressChanged(bar:SeekBar?,value:Int,fromUser:Boolean){threshold=0.35f+value/100f;generation++}
 override fun onStartTrackingTouch(bar:SeekBar?){}
 override fun onStopTrackingTouch(bar:SeekBar?){}
 })})
 toggle("Object tracking IDs",trackingEnabled){trackingEnabled=it;generation++}
 toggle("Image size trend (not distance)",motionEnabled){motionEnabled=it;generation++}
 panel.addView(Button(this).apply {text="Recording quality: "+if(quality==Quality.FHD)"1080p" else "720p";setOnClickListener{
 if(recording!=null || !record.isEnabled){status.text="Stop recording before changing quality"}else{
 quality=if(quality==Quality.FHD)Quality.HD else Quality.FHD
 text="Recording quality: "+if(quality==Quality.FHD)"1080p" else "720p"
 generation++;this@MainActivity.overlay.boxes=emptyList();this@MainActivity.overlay.invalidate();startCamera()
 }
 }})
 toggle("Confidence percentages",showConfidence){showConfidence=it;generation++}
 toggle("GPS speed",gpsEnabled){gpsEnabled=it;if(it){if(ContextCompat.checkSelfPermission(this,Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED) startGps() else gpsPermission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,Manifest.permission.ACCESS_COARSE_LOCATION))}else{locationManager.removeUpdates(gpsListener);speed.text="GPS off"}}
 toggle("Voice feedback (test only)",voiceEnabled){voiceEnabled=it;if(!it)tts?.stop()}
 panel.addView(TextView(this).apply {text="Unavailable: reliable vehicle motion prediction, oncoming traffic, cut-ins, lane departure, distance, traffic signals and AR navigation. No automatic braking or steering."})
 android.app.AlertDialog.Builder(this).setTitle("Feature controls • configure while parked").setView(ScrollView(this).apply{addView(panel)}).setPositiveButton("Close",null).show()
 }

 @Volatile private var closing=false
 private lateinit var speed:TextView
 private var tts:TextToSpeech?=null
 private var speechReady=false
 private var lastVideo:Uri?=null
 private val labeler by lazy { ImageLabeling.getClient(ImageLabelerOptions.Builder().setConfidenceThreshold(0.65f).build()) }
 private val locationManager by lazy { getSystemService(Context.LOCATION_SERVICE) as LocationManager }
 private val gpsListener=object:LocationListener {
 override fun onLocationChanged(location:Location){
 speed.text=if(location.hasSpeed()) String.format(Locale.US,"GPS  %.0f mph",location.speed*2.23694) else "GPS • speed unavailable"
 }
 }
 private val gpsPermission=registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()){ startGps() }
 private fun startGps(){
 if(!gpsEnabled)return
 if(ContextCompat.checkSelfPermission(this,Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED){speed.text="GPS • precise location not granted";return}
 try { locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER,1000L,0f,gpsListener);speed.text="GPS • acquiring signal" } catch(e:Exception){speed.text="GPS unavailable"}
 }


 private lateinit var status: TextView
 private lateinit var record: Button
 private var capture: VideoCapture<Recorder>? = null
 private var recording: Recording? = null
 private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { if(it) startCamera() else status.text="Camera permission required" }
 override fun onCreate(savedInstanceState: Bundle?) {
 super.onCreate(savedInstanceState)
 visionEnabled=prefs.getBoolean("Road object detection",false)
 trackingEnabled=prefs.getBoolean("Object tracking IDs",true)
 showConfidence=prefs.getBoolean("Confidence percentages",true)
 signalEnabled=prefs.getBoolean("Experimental signal color candidates",false)
 motionEnabled=prefs.getBoolean("Image size trend (not distance)",false)
 window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
 tts=TextToSpeech(this){ result -> speechReady=result==TextToSpeech.SUCCESS; if(speechReady) tts?.language=Locale.US }
 val root=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(16,12,16,12);setBackgroundColor(Color.rgb(15,22,30)) }
 status=TextView(this).apply { text="SMART DASHCAM PRO 0.7.2 • ROAD LAB"; textSize=18f }
 root.addView(status)
 speed=TextView(this).apply { text="GPS off";textSize=34f;setTextColor(Color.CYAN) }
 root.addView(speed)
 signStatus=TextView(this).apply {text="Speed limit — unknown | Signs —";textSize=16f;setTextColor(Color.rgb(255,205,100))}
 root.addView(signStatus)

 preview=PreviewView(this).apply { scaleType=PreviewView.ScaleType.FILL_CENTER; implementationMode=PreviewView.ImplementationMode.COMPATIBLE }
 overlay=DetectionOverlay(this)
 val cameraFrame=FrameLayout(this).apply { addView(preview,FrameLayout.LayoutParams(-1,-1)); addView(this@MainActivity.overlay,FrameLayout.LayoutParams(-1,-1)) }
 root.addView(cameraFrame, LinearLayout.LayoutParams(-1,0,1f))
 vision=TextView(this).apply { text=if(visionEnabled)"AI starting • experimental" else "AI vision off • experimental prototype"; textSize=14f }
 root.addView(vision)

 record=Button(this).apply { text="Start recording"; backgroundTintList=android.content.res.ColorStateList.valueOf(Color.rgb(155,45,50));isEnabled=false; setOnClickListener { toggleRecording() } }
 root.addView(record)
 val nav=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL }
 nav.addView(Button(this).apply { text="Maps";setOnClickListener { launch("geo:0,0") } },LinearLayout.LayoutParams(0,-2,1f))
 nav.addView(Button(this).apply { text="Waze";setOnClickListener { launch("https://waze.com/ul") } },LinearLayout.LayoutParams(0,-2,1f))
 nav.addView(Button(this).apply { text="Playback";setOnClickListener { val uri=lastVideo; if(uri==null) status.text="Record a clip first" else try{startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri,"video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))}catch(e:Exception){status.text="Open saved clip in Gallery"} } },LinearLayout.LayoutParams(0,-2,1f))
 root.addView(nav)
 root.addView(Button(this).apply { text="Feature controls";setOnClickListener { settings() } })
 root.addView(Button(this).apply { text="Test voice";setOnClickListener { if(voiceEnabled && speechReady) tts?.speak("Smart dashcam voice test. Experimental vision only.",TextToSpeech.QUEUE_FLUSH,null,"test") else status.text="Voice engine unavailable" } })

 setContentView(root)
 ViewCompat.setOnApplyWindowInsetsListener(root) { v, ins ->
 val bars=ins.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
 v.setPadding(16+bars.left,12+bars.top,16+bars.right,12+bars.bottom); ins
 }
 ViewCompat.requestApplyInsets(root)



 if(ContextCompat.checkSelfPermission(this,Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED) preview.post { if(!closing) startCamera() } else preview.postDelayed({ if(!closing) permission.launch(Manifest.permission.CAMERA) },500)
 }
 private fun launch(uri:String) { if(recording!=null){status.text="Stop recording before opening navigation";return}; try { startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(uri))) } catch(e:Exception){status.text="Navigation app unavailable"} }
 @OptIn(ExperimentalGetImage::class, TransformExperimental::class, androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
 private fun startCamera(){
 record.isEnabled=false;capture=null
 val future=ProcessCameraProvider.getInstance(this)
 future.addListener({
 try {
 val provider=future.get()
 val p=Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
 val recorder=Recorder.Builder().setQualitySelector(QualitySelector.from(quality,FallbackStrategy.lowerQualityOrHigherThan(quality))).build()
 val video=VideoCapture.withOutput(recorder)
 provider.unbindAll()
 val analysis=ImageAnalysis.Builder().setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888).setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
 analysis.setAnalyzer(worker) { frame ->
 val now=android.os.SystemClock.elapsedRealtime()
 if(closing || !visionEnabled || now-lastFrame<250){frame.close();return@setAnalyzer}
 lastFrame=now
 val frameGeneration=generation
 try {
 if(power.currentThermalStatus>=PowerManager.THERMAL_STATUS_SEVERE){
 runOnUiThread {overlay.boxes=emptyList();overlay.invalidate();vision.text="AI paused • phone temperature high"}
 return@setAnalyzer
 }
 val bitmap=frame.toBitmap()
 val rotated=Bitmap.createBitmap(bitmap,0,0,bitmap.width,bitmap.height,Matrix().apply{postRotate(frame.imageInfo.rotationDegrees.toFloat())},true)
 val source=ImageProxyTransformFactory().apply { isUsingRotationDegrees=false; isUsingCropRect=false }.getOutputTransform(frame)
 val crop=RectF(frame.cropRect)
 val rotation=Matrix().apply{postRotate(frame.imageInfo.rotationDegrees.toFloat())}
 val full=RectF(0f,0f,bitmap.width.toFloat(),bitmap.height.toFloat());rotation.mapRect(full);rotation.mapRect(crop);crop.offset(-full.left,-full.top)
 val model=roadDetector ?: ObjectDetector.createFromOptions(this,ObjectDetector.ObjectDetectorOptions.builder().setBaseOptions(BaseOptions.builder().setModelAssetPath("road.tflite").build()).setScoreThreshold(0.35f).setMaxResults(12).build()).also{roadDetector=it}
 val input=BitmapImageBuilder(rotated).build()
 val debugCopy=if(diagnostic) rotated.copy(Bitmap.Config.ARGB_8888,false) else null
 val signals=mutableListOf<String>()
 val detections=try {model.detect(input).detections().mapNotNull { d ->
 val c=d.categories().maxByOrNull{it.score()} ?: return@mapNotNull null
 if(c.score()<threshold || c.categoryName() !in roadLabels)return@mapNotNull null
 if(c.categoryName()=="stop sign")signals.add("Possible stop sign")
 if(c.categoryName()=="traffic light" && signalEnabled)signals.add("Signal candidate: "+signalCandidate(rotated,d.boundingBox()))
 RectF(d.boundingBox()) to (c.categoryName()+" "+(c.score()*100).toInt()+"%")
 }} finally {input.close()}
 val tracked=trackObjects(detections,now,frameGeneration)
 runOnUiThread {
 if(!closing && visionEnabled && generation==frameGeneration){
 val target=if(diagnostic)null else preview.outputTransform
 overlay.debugFrame=if(diagnostic)debugCopy else null
 overlay.boxes=if(diagnostic)tracked else if(target==null) emptyList() else tracked.map{(r,label)->
 val mapped=RectF(r);mapped.offset(full.left,full.top)
 val inverse=Matrix();if(rotation.invert(inverse))inverse.mapRect(mapped)
 CoordinateTransform(source,target).mapRect(mapped);mapped to label
 }
 overlay.invalidate()
 signStatus.text="Speed limit — unknown | "+(signals.distinct().joinToString(" • ").ifEmpty{"No sign candidate"})
 vision.text="Road objects: "+detections.size+" • experimental vision only"
 }
 }
 } catch(e:Exception){runOnUiThread{if(!closing && visionEnabled){overlay.boxes=emptyList();overlay.invalidate();vision.text="Road AI unavailable: "+e.javaClass.simpleName}}}
 finally {frame.close()}

 }
 val group=UseCaseGroup.Builder().addUseCase(p).addUseCase(video).addUseCase(analysis)
 preview.viewPort?.let { group.setViewPort(it) }
 val selector=selectedCameraId?.let { id -> CameraSelector.Builder().requireLensFacing(CameraSelector.LENS_FACING_BACK).addCameraFilter { infos -> infos.filter { androidx.camera.camera2.interop.Camera2CameraInfo.from(it).cameraId==id } }.build() } ?: CameraSelector.DEFAULT_BACK_CAMERA
 activeCamera=try{provider.bindToLifecycle(this,selector,group.build())}catch(e:Exception){
 if(selectedCameraId==null)throw e
 selectedCameraId=null;provider.unbindAll();status.text="Ultrawide unavailable • main camera fallback"
 provider.bindToLifecycle(this,CameraSelector.DEFAULT_BACK_CAMERA,group.build())
 }
 activeCamera?.let { cam -> cam.cameraInfo.zoomState.value?.let { z -> cam.cameraControl.setZoomRatio(requestedZoom.coerceIn(z.minZoomRatio,z.maxZoomRatio)) } }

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
 is VideoRecordEvent.Finalize -> { recording=null; record.text="Start recording"; record.isEnabled=true; if(!event.hasError()) lastVideo=event.outputResults.outputUri; status.text=if(event.hasError()) "Recording failed" else "Saved to Movies/SmartDashcam" }
 }
 }
 }
 override fun onDestroy(){closing=true; locationManager.removeUpdates(gpsListener); tts?.shutdown(); worker.execute {roadDetector?.close()}; worker.shutdown(); labeler.close(); super.onDestroy()}
 override fun onStart(){super.onStart();if(::speed.isInitialized) startGps()}
 override fun onStop(){locationManager.removeUpdates(gpsListener);recording?.stop(); recording=null; super.onStop() }
}

class DetectionOverlay(context:Context): View(context){
 var boxes:List<Pair<RectF,String>> = emptyList()
 var debugFrame:Bitmap?=null
 private val pen=Paint(Paint.ANTI_ALIAS_FLAG).apply { color=Color.CYAN; strokeWidth=4f; textSize=30f }
 override fun onDraw(canvas:Canvas){super.onDraw(canvas); val debug=debugFrame;canvas.save();if(debug!=null && !debug.isRecycled && debug.width>0 && debug.height>0){canvas.drawColor(Color.BLACK);val scale=minOf(width.toFloat()/debug.width,height.toFloat()/debug.height);canvas.translate((width-debug.width*scale)/2,(height-debug.height*scale)/2);canvas.scale(scale,scale);try{canvas.drawBitmap(debug,0f,0f,null)}catch(e:RuntimeException){debugFrame=null;boxes=emptyList()}}; for((rect,label) in boxes){pen.style=Paint.Style.STROKE;canvas.drawRect(rect,pen);pen.style=Paint.Style.FILL;canvas.drawText(label,rect.left, (rect.top-8).coerceAtLeast(32f),pen)};canvas.restore()}
}
