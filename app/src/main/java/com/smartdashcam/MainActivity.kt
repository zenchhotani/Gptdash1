package com.smartdashcam
import android.Manifest
import android.content.Intent
import android.content.ContentValues
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.*
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {
 private lateinit var preview: PreviewView
 private lateinit var status: TextView
 private lateinit var record: Button
 private var capture: VideoCapture<Recorder>? = null
 private var recording: Recording? = null
 private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { if(it) startCamera() else status.text="Camera permission required" }
 override fun onCreate(savedInstanceState: Bundle?) {
 super.onCreate(savedInstanceState)
 val root=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(16,48,16,32) }
 status=TextView(this).apply { text="Experimental dashcam • AI alerts not enabled"; textSize=18f }
 root.addView(status)
 preview=PreviewView(this)
 root.addView(preview, LinearLayout.LayoutParams(-1,0,1f))
 record=Button(this).apply { text="Start recording"; isEnabled=false; setOnClickListener { toggleRecording() } }
 root.addView(record)
 root.addView(Button(this).apply { text="Open Google Maps"; setOnClickListener { launch("geo:0,0") } })
 root.addView(Button(this).apply { text="Open Waze"; setOnClickListener { launch("https://waze.com/ul") } })
 setContentView(root)
 if(ContextCompat.checkSelfPermission(this,Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED) startCamera() else permission.launch(Manifest.permission.CAMERA)
 }
 private fun launch(uri:String) { if(recording!=null){status.text="Stop recording before opening navigation";return}; try { startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(uri))) } catch(e:Exception){status.text="Navigation app unavailable"} }
 private fun startCamera(){
 val future=ProcessCameraProvider.getInstance(this)
 future.addListener({
 try {
 val provider=future.get()
 val p=Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
 val recorder=Recorder.Builder().setQualitySelector(QualitySelector.from(Quality.HD)).build()
 val video=VideoCapture.withOutput(recorder)
 provider.unbindAll()
 provider.bindToLifecycle(this,CameraSelector.DEFAULT_BACK_CAMERA,p,video)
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
 is VideoRecordEvent.Start -> { record.text="Stop recording"; status.text="Recording • AI alerts not enabled" }
 is VideoRecordEvent.Finalize -> { recording=null; record.text="Start recording"; record.isEnabled=true; status.text=if(event.hasError()) "Recording failed" else "Saved to Movies/SmartDashcam" }
 }
 }
 }
 override fun onStop(){ recording?.stop(); recording=null; super.onStop() }
}
